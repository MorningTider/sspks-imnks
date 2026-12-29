package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.net.URI;
import java.util.Locale;

/** 同一 Git 地址的公开发行协议。只能使用部署认可的仓库来源，不接受用户指定 API URL。 */
enum GitForge {
    GITHUB,
    GITLAB,
    GITEE,
    FORGEJO,
    GIT;

    static GitForge standard(String origin) {
        return switch (origin) {
            case "https://github.com" -> GITHUB;
            case "https://gitlab.com" -> GITLAB;
            case "https://gitee.com" -> GITEE;
            case "https://codeberg.org" -> FORGEJO;
            default -> GIT;
        };
    }

    static String origin(URI uri) {
        return ("https://" +
            uri.getHost().toLowerCase(Locale.ROOT) +
            (uri.getPort() == -1 || uri.getPort() == 443
                ? ""
                : ":" + uri.getPort()));
    }

    static String path(String repository) {
        return URI.create(repository)
            .getRawPath()
            .replaceFirst("/$", "")
            .replaceFirst("[.]git$", "");
    }

    URI releases(String repository, int page) {
        String project = path(repository).substring(1);
        if (!project.matches("[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)+") ||
            (this != GITLAB && project.split("/").length != 2)) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_INVALID);
        String path = switch (this) {
            case GITLAB -> "/api/v4/projects/" +
                project.replace("/", "%2F") +
                "/releases?per_page=50";
            case GITEE -> "/api/v5/repos/" + project + "/releases?per_page=50";
            case FORGEJO -> "/api/v1/repos/" + project + "/releases?limit=50";
            default -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        };
        return URI.create(origin(URI.create(repository)) + path + "&page=" + page);
    }
}
