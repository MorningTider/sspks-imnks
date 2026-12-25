package com.morningtider.spk.build.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto.ImageEvidence;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.common.util.SensitiveText;
import jakarta.annotation.Resource;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 用现有日志列保存分阶段输出及镜像证据，兼容既有日志格式。
 */
@Component
public class BuildAttemptLogCodec {

    private static final int LIMIT_BYTES = 262144;
    private static final int ARCHIVE_LIMIT = 8 * 1024 * 1024;
    private static final String STRUCTURED_FILENAME = "build-stage-logs.json";
    private static final String REPORT_FILENAME = "build-stage-report.json";
    private static final String LOG_PREFIX = "SPK build stage logs ";
    private static final String REPORT_PREFIX = "SPK build stage report ";
    private static final Pattern CONTAINER_STAGE = Pattern.compile("build-spk|custom-stage-(?:[1-9]|1[0-2])");
    private static final Pattern IMAGE_ID = Pattern.compile("sha256:[a-f0-9]{64}");

    @Resource
    private ObjectMapper mapper;

    /**
     * 校验构建日志的大小及阶段归属。
     *
     * @param file 构建执行器提交的日志文件，可为空
     * @param phases 本次尝试的阶段记录
     * @param targetPlatform 领取时固定的目标架构
     * @return 用于保存的文本，可为空
     * @throws IOException 无法读写日志内容
     */
    public String encode(MultipartFile file,
        List<BuildAttemptPhaseDto> phases,
        String targetPlatform) throws IOException {
        if (file == null) {
            return null;
        }
        if (file.getSize() > LIMIT_BYTES || phases.isEmpty()) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        String input = new String(file.getBytes(), StandardCharsets.UTF_8);
        boolean report = REPORT_FILENAME.equals(file.getOriginalFilename());
        if (!report && !STRUCTURED_FILENAME.equals(file.getOriginalFilename())) {
            return input;
        }
        JsonNode parsed;
        try {
            parsed = mapper.readTree(input);
        } catch (JsonProcessingException error) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT, error);
        }
        if (parsed == null || !parsed.isObject()) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        Set<String> stages = phases
            .stream()
            .filter(phase -> phase.position() >= 0)
            .map(BuildAttemptPhaseDto::stage)
            .collect(Collectors.toSet());
        String attemptId = phases.getFirst().attemptId();
        if (!report) {
            return (LOG_PREFIX +
                attemptId +
                "\n" +
                mapper.writeValueAsString(readOutputs(parsed, stages)));
        }
        if (parsed.size() != 2 ||
            !parsed.path("phaseOutputs").isObject() ||
            !parsed.path("phaseImages").isObject()) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        StageReport stageReport = new StageReport(readOutputs(parsed.path("phaseOutputs"), stages),
            readImages(parsed.path("phaseImages"), stages, targetPlatform));
        return (REPORT_PREFIX +
            attemptId +
            "\n" +
            mapper.writeValueAsString(stageReport));
    }

    private Map<String, String> readOutputs(JsonNode node, Set<String> stages) {
        Map<String, String> outputs = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            if (!stages.contains(entry.getKey()) ||
                !entry.getValue().isTextual()) {
                throw new BuildException(BuildErrorCode.BUILD_INPUT);
            }
            outputs.put(entry.getKey(), entry.getValue().textValue());
        }
        return outputs;
    }

    private Map<String, ImageEvidence> readImages(JsonNode node,
        Set<String> stages,
        String targetPlatform) {
        Map<String, ImageEvidence> images = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String stage = entry.getKey();
            JsonNode image = entry.getValue();
            String id = image.path("actualImageId").textValue();
            String platform = image.path("actualImagePlatform").textValue();
            if (!stages.contains(stage) ||
                !CONTAINER_STAGE.matcher(stage).matches() ||
                !image.isObject() ||
                image.size() != 2 ||
                id == null ||
                !IMAGE_ID.matcher(id).matches() ||
                !targetPlatform.equals(platform)) {
                throw new BuildException(BuildErrorCode.BUILD_INPUT);
            }
            images.put(stage, new ImageEvidence(id, platform));
        }
        return images;
    }

    /**
     * 读取单次尝试的构建输出。
     *
     * @param log 数据库中保存的日志
     * @return 文本、阶段输出及实际镜像
     */
    public BuildAttemptLogDetailDto decode(BuildAttemptLogDto log) {
        String logsPrefix = LOG_PREFIX + log.attemptId() + "\n";
        String reportPrefix = REPORT_PREFIX + log.attemptId() + "\n";
        try {
            if (log.output().startsWith(reportPrefix)) {
                StageReport report = mapper.readValue(log.output().substring(reportPrefix.length()),
                    StageReport.class);
                return detail(log, report);
            }
            if (log.output().startsWith(logsPrefix)) {
                Map<String, String> outputs = mapper.readValue(log.output().substring(logsPrefix.length()),
                    new TypeReference<LinkedHashMap<String, String>>() {});
                return detail(log, new StageReport(outputs, Map.of()));
            }
        } catch (JsonProcessingException error) {
            return plainDetail(log);
        }
        return plainDetail(log);
    }

    private BuildAttemptLogDetailDto detail(BuildAttemptLogDto log,
        StageReport report) {
        String output = report
            .phaseOutputs()
            .entrySet()
            .stream()
            .map(stage -> "--- " + stage.getKey() + " ---\n" + stage.getValue())
            .collect(Collectors.joining("\n"));
        return new BuildAttemptLogDetailDto(log.attemptId(),
            output,
            report.phaseOutputs(),
            report.phaseImages(),
            log.archiveAvailable());
    }

    private BuildAttemptLogDetailDto plainDetail(BuildAttemptLogDto log) {
        return new BuildAttemptLogDetailDto(log.attemptId(),
            log.output(),
            Map.of(),
            Map.of(),
            log.archiveAvailable());
    }

    /**
     * 校验归档为大小受限的 gzip 文本，并编码用于 SQLite 日志列。
     *
     * @param file 执行端提交的归档，可为空
     * @return 可保存的编码，可为空
     * @throws IOException 无法读取上传文件
     */
    public String encodeArchive(MultipartFile file) throws IOException {
        if (file == null) {
            return null;
        }
        if (file.getSize() > ARCHIVE_LIMIT + 65536) {
            throw new BuildException(BuildErrorCode.BUILD_LOG_ARCHIVE_INVALID);
        }
        try (InputStream source = file.getInputStream();
            GZIPInputStream archive = new GZIPInputStream(source)) {
            long size = 0;
            byte[] buffer = new byte[8192];
            int count;
            while ((count = archive.read(buffer)) != -1) {
                size += count;
                if (size > ARCHIVE_LIMIT) {
                    throw new BuildException(BuildErrorCode.BUILD_LOG_ARCHIVE_INVALID);
                }
            }
            if (size == 0) {
                throw new BuildException(BuildErrorCode.BUILD_LOG_ARCHIVE_INVALID);
            }
        } catch (IOException invalid) {
            throw new BuildException(BuildErrorCode.BUILD_LOG_ARCHIVE_INVALID,
                invalid);
        }
        return Base64.getEncoder().encodeToString(file.getBytes());
    }

    /**
     * 从已保存的尝试中取得第一个匹配片段，优先搜索完整归档。
     *
     * @param attempt 尝试 ID，流程节点日志为空
     * @param stored 数据库中的日志
     * @param keyword 查询关键词
     * @param suppressSecrets 是否在匹配和截取前跳过含凭证的行
     * @return 首个可见片段，无匹配时为空
     */
    public String searchSnippet(String attempt,
        String stored,
        String keyword,
        boolean suppressSecrets) {
        String lowerKeyword = keyword.toLowerCase(Locale.ROOT);
        if (attempt == null) return matchText(stored,
            lowerKeyword,
            suppressSecrets);
        String prefix = "SPK build archive " + attempt + "\n";
        String preview = stored;
        if (stored.startsWith(prefix)) {
            // 非法封装不能作为明文预览返回给外部工具。
            if (suppressSecrets) preview = "";
            try {
                JsonNode envelope = mapper.readTree(stored.substring(prefix.length()));
                preview = envelope.path("preview").asText("");
                byte[] compressed = Base64.getDecoder().decode(envelope.path("archive").asText());
                try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                    byte[] bytes = gzip.readNBytes(ARCHIVE_LIMIT);
                    String match = matchText(new String(bytes, StandardCharsets.UTF_8),
                        lowerKeyword,
                        suppressSecrets);
                    // 阶段预览可能截掉长行开头的凭证名称，完整归档可用时不再搜索截断副本。
                    if (match != null || suppressSecrets) return match;
                }
            } catch (IOException | IllegalArgumentException invalidArchive) {
                // 历史归档损坏时仍保留阶段预览的查询能力。
            }
        }
        if (suppressSecrets && preview.startsWith("SPK build archive ")) return null;
        String output = decode(new BuildAttemptLogDto(attempt, preview, false)).output();
        if (suppressSecrets &&
            preview.equals(output) &&
            (preview.startsWith(LOG_PREFIX) ||
                preview.startsWith(REPORT_PREFIX))) return null;
        return matchText(output, lowerKeyword, suppressSecrets);
    }

    private String matchText(String text,
        String keyword,
        boolean suppressSecrets) {
        boolean privateKey = false;
        try (BufferedReader lines = new BufferedReader(new StringReader(text))) {
            for (String line = lines.readLine();
                line != null;
                line = lines.readLine()) {
                if (suppressSecrets) {
                    if (line.contains("-----BEGIN ") &&
                        line.contains("PRIVATE KEY")) privateKey = true;
                    if (privateKey) {
                        if (line.contains("-----END ") &&
                            line.contains("PRIVATE KEY")) privateKey = false;
                        continue;
                    }
                }
                int index = line.toLowerCase(Locale.ROOT).indexOf(keyword);
                if (index >= 0) {
                    if (suppressSecrets &&
                        SensitiveText.containsCredentials(line)) continue;
                    int start = Math.min(line.length(),
                        Math.max(0, index - 120));
                    return line.substring(start,
                        Math.min(line.length(), start + 480));
                }
            }
            return null;
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record StageReport(Map<String, String> phaseOutputs,
        Map<String, ImageEvidence> phaseImages) {}
}
