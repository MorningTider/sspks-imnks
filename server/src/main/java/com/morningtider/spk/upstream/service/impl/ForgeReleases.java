package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import jakarta.annotation.Resource;
import java.net.URI;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 从授权的 Git 主机读取公开发行版，始终以 Git 实际解析出的提交为准。 */
@Component
class ForgeReleases {

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private GitForgeCatalog catalog;

    @Resource
    private ForgeHttp http;

    @Resource
    private ForgeAssets assets;

    ForgeOriginDto selection(String repository) {
        return catalog.resolve(GitForge.origin(URI.create(repository)));
    }

    GitForge validate(String repository,
        String source,
        String ref,
        String branch,
        boolean extended,
        boolean authenticated) {
        git.validate(repository, "TAG", "version");
        switch (source) {
            case "LATEST_TAG", "RELEASE" -> {
                if (!ref.matches("[A-Za-z0-9_.-]{0,80}")) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            }
            case "FALLBACK" -> {
                if (ref.isBlank() && branch.isBlank()) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                if (!ref.isBlank()) git.validate(repository, "TAG", ref);
                if (!branch.isBlank()) git.validate(repository,
                    "BRANCH",
                    branch);
            }
            default -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        GitForge protocol =
            authenticated || "LATEST_TAG".equals(source)
                ? GitForge.GIT
                : GitForge.valueOf(selection(repository).provider());
        if (protocol == GitForge.GIT) {
            if (extended) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        } else protocol.releases(repository, 1);
        return protocol;
    }

    UpstreamCandidateDto preview(GitForge protocol,
        String repository,
        String source,
        String ref,
        String branch,
        boolean includePrereleases,
        GitRepositoryAccessDto access) {
        boolean fallback = "FALLBACK".equals(source);
        String prefix = fallback ? "" : ref;
        UpstreamCandidateDto candidate =
            protocol == GitForge.GIT
                ? git.latestTag(repository, prefix, access)
                : release(protocol, repository, prefix, includePrereleases);
        if (!fallback || candidate.commitSha() != null) return candidate;
        if (!ref.isBlank()) {
            candidate = git.lookup(repository, "TAG", ref, access);
            if (candidate.commitSha() != null) return candidate;
        }
        if (!branch.isBlank()) {
            candidate = git.lookup(repository, "BRANCH", branch, access);
            if (candidate.commitSha() != null) return candidate;
        }
        return new UpstreamCandidateDto("FALLBACK", null, null);
    }

    private UpstreamCandidateDto release(GitForge protocol,
        String repository,
        String prefix,
        boolean includePrereleases) {
        JsonNode release = find(protocol,
            repository,
            prefix,
            includePrereleases,
            null);
        if (release == null) return new UpstreamCandidateDto("RELEASE",
            null,
            null);
        return pin(protocol, repository, release);
    }

    GitForge requireNative(String repository, String tag) {
        git.validate(repository, "TAG", tag);
        return validate(repository, "RELEASE", "", "", true, false);
    }

    UpstreamCandidateDto byTag(String repository, String tag) {
        GitForge protocol = requireNative(repository, tag);
        JsonNode release = find(protocol, repository, "", true, tag);
        if (release == null) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        return pin(protocol, repository, release);
    }

    private UpstreamCandidateDto pin(GitForge protocol,
        String repository,
        JsonNode release) {
        String tag = release.path("tag_name").asText();
        return new UpstreamCandidateDto("RELEASE",
            tag,
            pinnedCommit(repository, release),
            assets.read(protocol, repository, tag, release.path("assets")));
    }

    /** 仅查询公开说明，不读取附件或校验文件。标签发生漂移时不使用其他提交的说明。 */
    String publicNotes(GitForge protocol,
        String repository,
        String tag,
        String commit) {
        git.validate(repository, "TAG", tag);
        JsonNode release = find(protocol, repository, "", true, tag);
        if (release == null || !pinnedCommit(repository, release).equals(commit)) return "";
        JsonNode text = release.path(protocol == GitForge.GITLAB ? "description" : "body");
        return text.isTextual() ? text.textValue() : "";
    }

    private String pinnedCommit(String repository, JsonNode release) {
        String tag = release.path("tag_name").asText();
        UpstreamCandidateDto resolved = git.lookup(repository,
            "TAG",
            tag,
            null);
        String commit = release.path("commit").path("id").asText("");
        if (resolved.commitSha() == null ||
            (!commit.isBlank() &&
                !commit.equalsIgnoreCase(resolved.commitSha()))) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        return resolved.commitSha();
    }

    private JsonNode find(GitForge protocol,
        String repository,
        String prefix,
        boolean includePrereleases,
        String exact) {
        JsonNode selected = null;
        GitVersions.ReleaseVersion best = null;
        long started = System.nanoTime();
        for (int page = 1; page <= 20; page++) {
            if (System.nanoTime() - started > Duration.ofSeconds(30).toNanos()) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
            JsonNode releases = http.releases(protocol.releases(repository, page));
            for (JsonNode entry : releases) {
                String tag = entry.path("tag_name").asText("");
                if (!tag.startsWith(prefix) ||
                    entry.path("draft").asBoolean() ||
                    entry.path("upcoming_release").asBoolean()) continue;
                if (exact != null) {
                    if (tag.equals(exact)) return entry;
                    continue;
                }
                boolean pre = entry.path("prerelease").asBoolean();
                GitVersions.ReleaseVersion version = GitVersions.releaseVersion(tag.substring(prefix.length()),
                    pre);
                if (version == null ||
                    (!includePrereleases &&
                        (pre || !version.suffix().isEmpty()))) continue;
                if (best == null || version.compareTo(best) > 0) {
                    selected = entry;
                    best = version;
                }
            }
            if (releases.size() < 50) return selected;
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_TAG_SCAN_LIMIT);
    }
}
