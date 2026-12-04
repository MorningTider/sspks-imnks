package com.morningtider.spk.build.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 用现有日志列保存分阶段输出，并兼容历史纯文本日志。
 */
@Component
public class BuildAttemptLogCodec {

    private static final int LIMIT_BYTES = 262144;
    private static final int ARCHIVE_LIMIT = 8 * 1024 * 1024;
    private static final String STRUCTURED_FILENAME = "build-stage-logs.json";

    @Resource
    private ObjectMapper mapper;

    /**
     * 校验构建日志的大小及阶段归属。
     *
     * @param file 构建执行器提交的日志文件，可为空
     * @param phases 本次尝试的阶段记录
     * @return 用于保存的文本，可为空
     * @throws IOException 无法读写日志内容
     */
    public String encode(MultipartFile file,
        List<BuildAttemptPhaseDto> phases) throws IOException {
        if (file == null) {
            return null;
        }
        if (file.getSize() > LIMIT_BYTES || phases.isEmpty()) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        String input = new String(file.getBytes(), StandardCharsets.UTF_8);
        if (!STRUCTURED_FILENAME.equals(file.getOriginalFilename())) {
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
        Map<String, String> outputs = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : parsed.properties()) {
            if (!stages.contains(entry.getKey()) ||
                !entry.getValue().isTextual()) {
                throw new BuildException(BuildErrorCode.BUILD_INPUT);
            }
            outputs.put(entry.getKey(), entry.getValue().textValue());
        }
        return (prefix(phases.getFirst().attemptId()) +
            mapper.writeValueAsString(outputs));
    }

    /**
     * 读取单次尝试的构建输出。
     *
     * @param log 数据库中保存的日志
     * @return 文本及阶段输出索引
     */
    public BuildAttemptLogDetailDto decode(BuildAttemptLogDto log) {
        String prefix = prefix(log.attemptId());
        if (log.output().startsWith(prefix)) {
            try {
                Map<String, String> outputs = mapper.readValue(log.output().substring(prefix.length()),
                    new TypeReference<LinkedHashMap<String, String>>() {});
                String output = outputs
                    .entrySet()
                    .stream()
                    .map(stage ->
                            "--- " +
                            stage.getKey() +
                            " ---\n" +
                            stage.getValue())
                    .collect(Collectors.joining("\n"));
                return new BuildAttemptLogDetailDto(log.attemptId(),
                    output,
                    outputs,
                    log.archiveAvailable());
            } catch (JsonProcessingException error) {
                return new BuildAttemptLogDetailDto(log.attemptId(),
                    log.output(),
                    Map.of(),
                    log.archiveAvailable());
            }
        }
        return new BuildAttemptLogDetailDto(log.attemptId(),
            log.output(),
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

    private String prefix(String attemptId) {
        return "SPK build stage logs " + attemptId + "\n";
    }
}
