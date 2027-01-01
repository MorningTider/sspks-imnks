package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.ReleaseStatusDo;
import com.morningtider.spk.upstream.entity.UpstreamObservationDo;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.upstream.mapper.UpstreamObservationMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 已成功读取的发行记录与运行历史共同确定最高版本。临时网络错误不改变观测。
 * 重发批次跨进程重启保持不变，只有标签内容发生变化才生成新批次。
 */
@Component
public class ReleaseTracking {

    @Resource
    private ReleaseTrackingMapper records;

    @Resource
    private UpstreamObservationMapper observations;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private ObjectMapper json;

    @Resource
    private PlatformEventService events;

    static boolean tracks(String source) {
        return ("RELEASE".equals(source) ||
            "LATEST_TAG".equals(source) ||
            "TAG".equals(source));
    }

    /** 只用本地历史初始化，不访问上游、不补触发旧版本，也不发送历史变更通知。 */
    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    @Transactional
    public void initialize() throws JsonProcessingException {
        for (String id : records.missing()) {
            UpstreamProjectDo project = projects.selectById(id);
            if (project == null) continue;
            ReleaseStatusDo best = null;
            String prefix = prefix(project);
            for (String text : records.successful(id,
                project.getRepository())) {
                UpstreamCandidateDto c = json.readValue(text,
                    UpstreamCandidateDto.class);
                String expected = "LATEST_TAG".equals(project.getSource())
                    ? "TAG"
                    : project.getSource();
                if (!expected.equals(c.source()) ||
                    c.ref() == null ||
                    c.commitSha() == null ||
                    !c.ref().startsWith(prefix)) continue;
                if ("TAG".equals(project.getSource()) &&
                    !project.getRefName().equals(c.ref())) continue;
                if ("RELEASE".equals(expected) &&
                    !Boolean.TRUE.equals(projects.includePrereleases(id)) &&
                    GitVersions.versionTag(c.ref(), prefix) == null) continue;
                ReleaseStatusDo candidate = advance(id, prefix, best, c, null);
                if (!"WITHDRAWN".equals(candidate.status())) best = candidate;
            }
            ReleaseStatusDo seed = empty(id);
            if (best != null) seed = new ReleaseStatusDo(id,
                null,
                best.highestRef(),
                null,
                best.highestKey(),
                best.generation(),
                false,
                "UNKNOWN",
                "已从历史成功运行恢复最高版本，等待上游检查。",
                null);
            UpstreamObservationDo last = observations.selectById(id);
            if (last != null &&
                last
                    .getConfiguration()
                    .startsWith(String.join("\n",
                            project.getRepository(),
                            project.getSource(),
                            project.getRefName(),
                            project.getFallbackBranch()))) {
                String raw = observations.assetSnapshot(id);
                List<UpstreamAssetDto> assets =
                    raw == null
                        ? List.of()
                        : json.readValue(raw,
                              new TypeReference<List<UpstreamAssetDto>>() {});
                UpstreamCandidateDto current = new UpstreamCandidateDto(last.getSource(),
                    last.getRefName().isBlank() ? null : last.getRefName(),
                    last.getCommitSha().isBlank() ? null : last.getCommitSha(),
                    assets);
                seed = advance(id,
                    prefix,
                    seed,
                    current,
                    Instant.parse(last.getCheckedAt()).toEpochMilli());
            }
            records.save(seed);
        }
    }

    void reset(UpstreamProjectDo project) {
        if (tracks(project.getSource())) records.save(empty(project.getId()));
        else records.clear(project.getId());
    }

    private static ReleaseStatusDo empty(String id) {
        return new ReleaseStatusDo(id,
            null,
            null,
            null,
            null,
            UUID.randomUUID().toString(),
            false,
            "UNKNOWN",
            "等待首次成功检查。",
            null);
    }

    private static String prefix(UpstreamProjectDo project) {
        return "TAG".equals(project.getSource()) ? "" : project.getRefName();
    }

    // 返回 true 只替代可自动处理的发行异常。其他来源、旧人工挂起和未受验证保护的流程仍保留原有复核。
    boolean observe(UpstreamProjectDo project, UpstreamCandidateDto candidate) {
        if (!tracks(project.getSource())) return false;
        String id = project.getId();
        ReleaseStatusDo before = records.find(id);
        ReleaseStatusDo next = advance(id,
            prefix(project),
            before,
            candidate,
            System.currentTimeMillis());
        records.save(next);
        boolean changed =
            before == null ||
            !next.status().equals(before.status()) ||
            !next.generation().equals(before.generation());
        if (changed) {
            if ("CURRENT".equals(next.status())) {
                if (before != null && "WITHDRAWN".equals(before.status())) events.record("UPSTREAM", id, "RECOVERED", null);
            } else if (!"UNKNOWN".equals(next.status())) events.record("UPSTREAM",
                id,
                next.status(),
                null);
        }
        if ("WITHDRAWN".equals(next.status())) return true;
        if (!next.reissue()) return false;
        UpstreamWorkflowDo workflow = workflows.selectById(id);
        if (workflow == null || !workflow.isScheduled()) return false;
        try {
            return verifiedBuild(json.readValue(workflow.getStepsJson(),
                    new TypeReference<List<Step>>() {}));
        } catch (JsonProcessingException invalid) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_REVISION_INVALID,
                invalid);
        }
    }

    static boolean verifiedBuild(List<Step> steps) {
        boolean build = false;
        for (Step step : steps) {
            if (step.kind() == Kind.BUILD_SPK ||
                step.kind() == Kind.PACKAGE_SPK ||
                step.kind() == Kind.BUILD_APPLICATION) build = true;
            if (build && step.kind() == Kind.VERIFY_SPK) return true;
        }
        return false;
    }

    static ReleaseStatusDo advance(String id,
        String prefix,
        ReleaseStatusDo prior,
        UpstreamCandidateDto candidate,
        Long checked) {
        ReleaseStatusDo old = prior == null ? empty(id) : prior;
        String ref = candidate.commitSha() == null ? null : candidate.ref();
        String key = ref == null ? null : identity(candidate);
        String highest = old.highestRef();
        if (ref == null && highest == null) return new ReleaseStatusDo(id,
            null,
            null,
            null,
            null,
            old.generation(),
            false,
            "UNKNOWN",
            "当前没有可用的发行版本。",
            checked);
        if (ref == null ||
            (highest != null &&
                GitVersions.isVersionDecrease(candidate.source(),
                    prefix,
                    highest,
                    ref))) {
            return new ReleaseStatusDo(id,
                ref,
                highest,
                key,
                old.highestKey(),
                old.generation(),
                old.reissue(),
                "WITHDRAWN",
                ref == null
                    ? "上游未返回可用版本，保留已发布包并继续检查。"
                    : "上游低于历史最高版本，已阻止降级并继续检查。",
                checked);
        }
        boolean same = ref.equals(highest);
        boolean restored = "WITHDRAWN".equals(old.status());
        boolean replacement = same && !key.equals(old.highestKey());
        boolean reissue = replacement || (same && old.reissue());
        String generation =
            !same || replacement
                ? UUID.randomUUID().toString()
                : old.generation();
        boolean unchangedReturn =
            same &&
            !replacement &&
            (restored || "RESTORED".equals(old.status()));
        String status = unchangedReturn
            ? "RESTORED"
            : reissue
              ? "REISSUED"
              : "CURRENT";
        String reason = switch (status) {
            case "REISSUED" -> "同名标签的提交或附件发生变化，需重新构建并验证。";
            case "RESTORED" -> "最高版本已恢复，提交和附件与此前相同。";
            default -> "当前上游已达到历史最高版本。";
        };
        return new ReleaseStatusDo(id,
            ref,
            ref,
            key,
            key,
            generation,
            reissue,
            status,
            reason,
            checked);
    }

    // 不让 API 下载地址、附件顺序和临时签名变化触发重发。无摘要时比较上游提供的文件修订和固定地址。
    static List<String> assetIdentity(List<UpstreamAssetDto> assets) {
        return Objects.requireNonNullElse(assets, List.<UpstreamAssetDto>of())
            .stream()
            .map(a -> {
                String digest = Objects.toString(a.digest(), "");
                String fallback = digest.isBlank()
                    ? Objects.toString(a.revision(), "") +
                      "\0" +
                      Objects.toString(a.downloadUrl(), "").split("[?#]", 2)[0]
                    : "";
                return String.join("\0",
                    a.name(),
                    Long.toString(a.size()),
                    digest,
                    fallback);
            })
            .sorted()
            .toList();
    }

    static String identity(UpstreamCandidateDto c) {
        String text = String.join("\0",
            c.source(),
            c.ref(),
            c.commitSha(),
            String.join("\0", assetIdentity(c.assets())));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
