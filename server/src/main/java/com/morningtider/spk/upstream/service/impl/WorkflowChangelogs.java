package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.ai.service.AiChangelogService;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChangelogMode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 根据运行快照的仓库、标签和固定提交生成更新日志。手填内容只在组包时读取。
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
    private HttpsGitVersionLookup git;

    @Resource
    private GitCredentialService credentials;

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

        boolean custom = mode == ChangelogMode.AI_CUSTOM;
        String repository = source.repository();
        UpstreamCandidateDto candidate = source.candidate();
        if (repository == null || repository.isBlank() || candidate == null ||
            UpstreamCandidateDto.WORKSPACE.equals(candidate.source()) ||
            candidate.commitSha() == null || !candidate.commitSha().matches("[a-f0-9]{40}") ||
            UpstreamCandidateDto.EMPTY_WORKSPACE.equals(candidate.commitSha())) {
            return packageVersion(custom, "缺少固定仓库或提交");
        }
        // 仅显式选择时允许随套件公开绑定凭证的提交标题。此分支不进入 AI 或公开 API。
        if (mode == ChangelogMode.COMMIT) return pinnedTitle(source);
        if (source.credentialId() != null) {
            return packageVersion(custom, "本次仓库绑定了 Git 凭证，未选择公开提交标题");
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
                return packageVersion(custom, "仓库未启用公开发行协议");
            }
            String path = GitForge.path(repository);
            name = path.substring(path.lastIndexOf('/') + 1);
        }
        String ref = candidate.ref();
        boolean tagged = List.of("RELEASE", "TAG", "LATEST_TAG").contains(candidate.source())
            && ref != null && !ref.isBlank();
        String notes = tagged ? releaseNotes(protocol, repository, candidate) : "";
        String original = singleLine(notes);
        boolean useTitle = original.isEmpty();
        if (useTitle) {
            try {
                original = singleLine(protocol == GitForge.GITHUB
                    ? versions.publicCommitTitle(repository, candidate.commitSha())
                    : git.commitTitle(repository, candidate.commitSha(), null));
            } catch (UpstreamException unavailable) {
                original = "";
            }
        }
        if (original.isEmpty()) {
            if (tagged) {
                String text = "本次使用上游 " + name + " " + ref + "。";
                return new Resolution(new BuildChangelogDto(singleLine(text), custom),
                    "未获取到公开发行说明或提交标题，更新日志使用本次上游名称和标签。");
            }
            String commit = candidate.commitSha().substring(0, 12);
            String branch = "BRANCH".equals(candidate.source()) ? " 的 " + ref + " 分支" : "";
            String text = "本次使用 " + name + branch + "，提交 " + commit + "。";
            return new Resolution(new BuildChangelogDto(singleLine(text), custom),
                "未获取到公开提交标题，更新日志使用本次上游提交号。");
        }
        String origin = useTitle ? "公开提交标题" : "上游发行说明";
        if (mode == ChangelogMode.AI || custom) {
            String summary = singleLine(summaries.summarize(projectId, useTitle ? original : notes));
            if (!summary.isEmpty()) {
                return new Resolution(new BuildChangelogDto(summary, custom),
                    "更新日志使用" + origin + "的 AI 中文摘要。");
            }
            return new Resolution(new BuildChangelogDto(original, custom),
                "未生成中文摘要，更新日志回退到" + origin + "原文。");
        }
        return new Resolution(new BuildChangelogDto(original, false),
            "更新日志使用" + origin + "。");
    }

    private String releaseNotes(GitForge protocol,
        String repository,
        UpstreamCandidateDto candidate) {
        try {
            return protocol == GitForge.GITHUB
                ? versions.releaseNotesByTag(repository, candidate.ref())
                : forges.publicNotes(protocol,
                      repository,
                      candidate.ref(),
                      candidate.commitSha());
        } catch (UpstreamException unavailable) {
            return "";
        }
    }

    private Resolution pinnedTitle(SourceSnapshot source) {
        String repository = source.repository();
        String commit = source.candidate().commitSha();
        try {
            GitRepositoryAccessDto access =
                source.credentialId() == null
                    ? null
                    : credentials.resolve(source.credentialId(), repository);
            String title = singleLine(git.commitTitle(repository, commit, access));
            if (title.isEmpty()) return packageVersion(false,
                "本次提交标题为空");
            return new Resolution(new BuildChangelogDto(title, false),
                "更新日志使用本次锁定的提交标题。");
        } catch (UpstreamException unavailable) {
            return packageVersion(false,
                "无法读取锁定的提交标题，请检查 Git 出口、仓库授权和提交是否可用");
        }
    }

    private Resolution packageVersion(boolean custom, String reason) {
        return new Resolution(new BuildChangelogDto(null, custom),
            reason + "，更新日志使用本次套件名称和版本。");
    }

    private String singleLine(String notes) {
        if (notes == null) return "";
        String text = notes.replaceAll("[\\p{Cc}\\p{Z}\\p{Cf}]+", " ").strip();
        if (text.codePointCount(0, text.length()) <= MAX_CODE_POINTS) return text;
        return (text.substring(0, text.offsetByCodePoints(0, MAX_CODE_POINTS - 1)) +
            "…");
    }
}
