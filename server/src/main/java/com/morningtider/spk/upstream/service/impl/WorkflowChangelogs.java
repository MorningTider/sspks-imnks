package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.ai.service.AiChangelogService;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChangelogMode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 根据运行快照中的仓库和完整标签生成更新日志。手填内容只在组包时读取。
 */
@Component
class WorkflowChangelogs {

    private static final int MAX_CODE_POINTS = 800;
    private static final Pattern GITHUB = Pattern.compile("https://github[.]com/[a-zA-Z0-9-]+/([a-zA-Z0-9_.-]+?)(?:[.]git)?/?");

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private ForgeReleases forges;

    @Resource
    private AiChangelogService summaries;

    record Resolution(BuildChangelogDto changelog, String message) {
        static final Resolution UNCHANGED = new Resolution(null, "");
    }

    // prettier-ignore
    Resolution resolve(String projectId
            , Step step
            , SourceSnapshot source) {
        ChangelogMode mode =
            step.settings() == null ? null : step.settings().changelogMode();
        if (step.kind() != Kind.PACKAGE_SPK || mode == ChangelogMode.MANUAL) {
            return Resolution.UNCHANGED;
        }

        // 私有仓库、工作区及未固定仓库的早期运行只使用可公开的套件名和实际打包版本。
        boolean custom = mode == ChangelogMode.AI_CUSTOM;
        String repository = source.repository();
        if (source.credentialId() != null || repository == null || repository.isBlank()) {
            return packageVersion(custom);
        }
        GitForge protocol;
        String name;
        Matcher github = GITHUB.matcher(repository);
        if (github.matches()) {
            protocol = GitForge.GITHUB;
            name = github.group(1);
        } else {
            try {
                // 只接受部署授权并支持原生发行协议的来源。通用 Git 没有公开发行说明。
                protocol = forges.validate(repository, "RELEASE", "", "", true, false);
            } catch (UpstreamException unavailable) {
                return packageVersion(custom);
            }
            String path = GitForge.path(repository);
            name = path.substring(path.lastIndexOf('/') + 1);
        }
        UpstreamCandidateDto candidate = source.candidate();
        String ref = candidate.ref();
        if (!List.of("RELEASE", "TAG", "LATEST_TAG").contains(candidate.source()) ||
            ref == null ||
            ref.isBlank()) {
            String commit = candidate.commitSha().substring(0, 12);
            String branch = "BRANCH".equals(candidate.source()) ? " 的 " + ref + " 分支" : "";
            String text = "本次使用 " + name + branch + "，提交 " + commit + "。";
            return new Resolution(new BuildChangelogDto(singleLine(text), custom),
                "更新日志使用本次上游提交。");
        }

        String notes;
        try {
            notes = protocol == GitForge.GITHUB
                ? versions.releaseNotesByTag(repository, ref)
                : forges.publicNotes(protocol, repository, ref, candidate.commitSha());
        } catch (UpstreamException failure) {
            notes = null;
        }
        String original = singleLine(notes);
        if (original.isEmpty()) {
            String text = "本次使用上游 " + name + " " + ref + "。";
            return new Resolution(new BuildChangelogDto(singleLine(text), custom),
                "未获取到对应的公开发行说明，更新日志使用本次上游名称和标签。");
        }
        if (mode == ChangelogMode.AI || custom) {
            String summary = singleLine(summaries.summarize(projectId, notes));
            if (!summary.isEmpty()) {
                return new Resolution(new BuildChangelogDto(summary, custom),
                    "更新日志使用 AI 中文摘要。");
            }
            return new Resolution(new BuildChangelogDto(original, custom),
                "未生成中文摘要，更新日志回退到上游原文。");
        }
        return new Resolution(new BuildChangelogDto(original, false),
            "更新日志使用上游发行说明。");
    }

    private Resolution packageVersion(boolean custom) {
        return new Resolution(new BuildChangelogDto(null, custom),
            "更新日志使用本次套件名称和版本。");
    }

    private String singleLine(String notes) {
        if (notes == null) return "";
        String text = notes.replaceAll("[\\p{Cc}\\p{Z}\\p{Cf}]+", " ").strip();
        if (text.codePointCount(0, text.length()) <= MAX_CODE_POINTS) return text;
        return (text.substring(0, text.offsetByCodePoints(0, MAX_CODE_POINTS - 1)) +
            "…");
    }
}
