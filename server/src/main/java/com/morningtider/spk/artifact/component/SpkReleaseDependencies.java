package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 公开发布逐个核对静态校验过的目标。只读评估可刷新第三方目录，
 * 发布事务复用已校验文件、当前本地供源范围和短时外部目录，不在持锁时访问网络。
 */
@Component
public class SpkReleaseDependencies {

    @Resource
    private DependencyAvailabilityService availability;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private ObjectMapper json;

    /**
     * 在写事务之前解析候选依赖，并给审核人提示第一条阻断原因。
     *
     * @param item 待发布安装包
     * @param runId 可选的流程运行
     * @return 阻断原因，无阻断时为空
     */
    public String prepare(SpkArtifactDto item, String runId) {
        return prepare(item, runId, null);
    }

    /** 自动发布预检使用规则绑定的完整机型和固件。 */
    public String prepare(SpkArtifactDto item,
        String runId,
        PublicationTargetDto target) {
        if ("PUBLISHED".equals(item.getState())) return null;
        for (Profile profile : profiles(item, runId, target)) {
            DependencyAvailabilityDto result = availability.evaluate(item.getId(),
                profile.firmware(),
                profile.target());
            if (!result.canPublish()) return describe(result);
        }
        return null;
    }

    /**
     * 每个实际发布入口在修改状态前复核。已验证的文件必须属于本次制品。
     *
     * @param item 当前制品
     * @param file 事务内核实过文件属性的摘要校验结果
     * @param runId 可选的流程运行
     */
    public void require(SpkArtifactDto item,
        SpkFileVerification file,
        String runId) {
        require(item, file, runId, null);
    }

    /** 自动发布在事务中按预检时的同一目标复核依赖。 */
    public void require(SpkArtifactDto item,
        SpkFileVerification file,
        String runId,
        PublicationTargetDto target) {
        if (!item.getId().equals(file.id()) ||
            !item.getSha256().equals(file.sha256())) throw blocked();
        for (Profile profile : profiles(item, runId, target)) {
            DependencyAvailabilityDto result = availability.evaluateVerified(file,
                profile.firmware(),
                profile.target());
            if (!result.canPublish()) throw blocked();
        }
    }

    /**
     * 汇总可供发布操作直接展示的诊断。
     *
     * @param report 依赖分析
     * @return 脱敏的阻断说明
     */
    public static String describe(DependencyAvailabilityDto report) {
        return report
            .items()
            .stream()
            .filter(item -> "BLOCKED".equals(item.verdict()))
            .map(item ->
                    "依赖未满足 · " + item.packageId() + " · " + item.reason())
            .findFirst()
            .orElse("必需依赖未满足，请查看依赖分析");
    }

    private Set<Profile> profiles(SpkArtifactDto item,
        String runId,
        PublicationTargetDto device) {
        if (device != null) {
            if (device.machine() == null || runId != null) throw blocked();
            return Set.of(new Profile(device.firmware(), device.machine()));
        }
        Set<Profile> profiles = new LinkedHashSet<>();
        if (runId != null) {
            UpstreamWorkflowRunDo run = runs.selectById(runId);
            String runtime = runs.runtime(runId);
            if (run != null && runtime != null) {
                try {
                    JsonNode nodes = json.readTree(runtime);
                    for (JsonNode step : json.readTree(run.getStepsJson())) {
                        JsonNode slot = nodes.path(step.path("id").asText());
                        if (!"SUCCEEDED".equals(slot.path("state").asText())) continue;
                        if ("APPROVAL".equals(step.path("kind").asText()) &&
                            slot.path("decision").asBoolean() &&
                            includesArtifact(slot, item.getId())) {
                            JsonNode selected = step
                                .path("settings")
                                .path("approval")
                                .path("publishTarget");
                            if (selected.isObject()) {
                                add(profiles,
                                    selected.path("firmware").asText(),
                                    selected.path("architecture").asText(null),
                                    selected.path("model").asText(null));
                            }
                        }
                        if ("VERIFY_SPK".equals(step.path("kind").asText()) &&
                            item
                                .getId()
                                .equals(slot.path("artifactId").asText(null))) {
                            add(profiles,
                                step.path("value").asText(),
                                step.path("targetArchitecture").asText(null),
                                step
                                    .path("settings")
                                    .path("checks")
                                    .path("targetModel")
                                    .asText(null));
                        }
                        if ("FOR_EACH".equals(step.path("kind").asText()) &&
                            "SPK_MATRIX".equals(step.path("value").asText())) {
                            for (JsonNode target : slot
                                .path("outputs")
                                .path("targets")) {
                                if (item
                                        .getId()
                                        .equals(target
                                                .path("artifactId")
                                                .asText(null))) {
                                    add(profiles,
                                        target.path("firmware").asText(),
                                        target
                                            .path("architecture")
                                            .asText(null),
                                        target.path("model").asText(null));
                                }
                            }
                        }
                    }
                } catch (JsonProcessingException failure) {
                    throw new ArtifactException(ArtifactErrorCode.SPK_REQUIRED_DEPENDENCY,
                        failure);
                }
            }
        }
        if (profiles.isEmpty()) {
            String firmware = settings.acceptanceFirmware();
            for (String arch : item
                .getArch()
                .strip()
                .toLowerCase(Locale.ROOT)
                .split("\\s+")) {
                if (SpkArchitecture.validTarget(arch)) profiles.add(new Profile(firmware, new DsmTarget(null, arch)));
            }
            if (profiles.isEmpty()) profiles.add(new Profile(firmware, null));
        }
        return profiles;
    }

    /** 审批节点可一次处理多架构制品。 */
    private boolean includesArtifact(JsonNode slot, String artifactId) {
        if (artifactId.equals(slot.path("artifactId").asText(null))) return true;
        for (JsonNode id : slot.path("outputs").path("artifactIds")) {
            if (artifactId.equals(id.asText(null))) return true;
        }
        return false;
    }

    private void add(Set<Profile> profiles,
        String firmware,
        String arch,
        String model) {
        DsmTarget target = DsmTarget.workflow(arch, model);
        if (target == null) throw blocked();
        profiles.add(new Profile(firmware, target));
    }

    private ArtifactException blocked() {
        return new ArtifactException(ArtifactErrorCode.SPK_REQUIRED_DEPENDENCY);
    }

    private record Profile(String firmware, DsmTarget target) {}
}
