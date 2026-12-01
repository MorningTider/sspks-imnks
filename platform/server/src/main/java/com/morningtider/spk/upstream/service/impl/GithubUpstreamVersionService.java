package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 仅访问 GitHub REST API，解析正式发行版或显式引用。
 */
@Service
public class GithubUpstreamVersionService implements UpstreamVersionService {

    private static final Pattern REPOSITORY = Pattern.compile(
        "https://github[.]com/([a-zA-Z0-9-]{1,39})/([a-zA-Z0-9_.-]{1,100})/?"
    );

    private final RestClient client = githubClient();

    // prettier-ignore
    @Override
    public UpstreamCandidateDto preview(String repository
            , String source
            , String ref
            , String fallbackBranch) {
        validate(repository, source, ref, fallbackBranch);
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        return switch (source) {
            case "RELEASE" -> release(owner, repo);
            case "TAG" -> new UpstreamCandidateDto(
                source,
                ref,
                resolve(owner, repo, "tags", ref)
            );
            case "BRANCH" -> new UpstreamCandidateDto(
                source,
                ref,
                resolve(owner, repo, "heads", ref)
            );
            case "FALLBACK" -> fallback(owner, repo, ref, fallbackBranch);
            default -> throw new ServiceException(
                PlatformErrorCode.UPSTREAM_INPUT
            );
        };
    }

    // prettier-ignore
    @Override
    public void validate(String repository
            , String source
            , String ref
            , String fallbackBranch) {
        Matcher address = REPOSITORY.matcher(repository.strip());
        if (!address.matches()) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
        }
        String repo = address.group(2).replaceFirst("[.]git$", "");
        if (repo.isEmpty() || ".".equals(repo) || "..".equals(repo)) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
        }
        switch (source) {
            case "RELEASE" -> { }
            case "TAG", "BRANCH" -> requireRef(ref);
            case "FALLBACK" -> {
                if (ref.isBlank() && fallbackBranch.isBlank()) {
                    throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
                }
                if (!ref.isBlank()) requireRef(ref);
                if (!fallbackBranch.isBlank()) requireRef(fallbackBranch);
            }
            default -> throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
        }
    }

    private static RestClient githubClient() {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
            http
        );
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder()
            .requestFactory(factory)
            .baseUrl("https://api.github.com")
            .defaultHeader("Accept", "application/vnd.github+json")
            .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
            .build();
    }

    private UpstreamCandidateDto release(String owner, String repo) {
        JsonNode release = get(
            "/repos/{owner}/{repo}/releases/latest",
            owner,
            repo
        );
        if (release == null) {
            if (get("/repos/{owner}/{repo}", owner, repo) == null) {
                throw new ServiceException(
                    PlatformErrorCode.UPSTREAM_NOT_FOUND
                );
            }
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        String tag = release.path("tag_name").asText();
        if (tag.isBlank()) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return new UpstreamCandidateDto(
            "RELEASE",
            tag,
            resolve(owner, repo, "tags", tag),
            releaseAssets(release.path("assets"))
        );
    }

    /**
     * 提取 GitHub 提供的公开发行附件，保留上游摘要供人工校验。
     */
    private List<UpstreamAssetDto> releaseAssets(JsonNode assets) {
        List<UpstreamAssetDto> result = new ArrayList<>();
        for (JsonNode asset : assets) {
            String name = asset.path("name").asText();
            String url = asset.path("browser_download_url").asText();
            long size = asset.path("size").asLong(-1);
            if (
                name.isBlank() ||
                size < 0 ||
                !url.matches(
                    "https://github[.]com/[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+/releases/download/[^\\s]+"
                )
            ) {
                continue;
            }
            result.add(
                new UpstreamAssetDto(
                    name,
                    size,
                    asset.path("digest").asText(null),
                    url
                )
            );
        }
        return List.copyOf(result);
    }

    /**
     * 只在前一来源没有结果时继续查询指定引用。
     */
    // prettier-ignore
    private UpstreamCandidateDto fallback(String owner
            , String repo
            , String tag
            , String branch) {
        UpstreamCandidateDto formalRelease = release(owner, repo);
        if (formalRelease.commitSha() != null) {
            return formalRelease;
        }
        if (!tag.isBlank()) {
            String sha = resolveIfPresent(owner, repo, "tags", tag);
            if (sha != null) {
                return new UpstreamCandidateDto("TAG", tag, sha);
            }
        }
        if (!branch.isBlank()) {
            String sha = resolveIfPresent(owner, repo, "heads", branch);
            if (sha != null) {
                return new UpstreamCandidateDto("BRANCH", branch, sha);
            }
        }
        return new UpstreamCandidateDto("FALLBACK", null, null);
    }

    // prettier-ignore
    private String resolve(String owner
            , String repo
            , String namespace
            , String ref) {
        String sha = resolveIfPresent(owner, repo, namespace, ref);
        if (sha == null) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_NOT_FOUND);
        }
        return sha;
    }

    // prettier-ignore
    private String resolveIfPresent(String owner
            , String repo
            , String namespace
            , String ref) {
        JsonNode response = get("/repos/{owner}/{repo}/git/ref/{namespace}/{ref}", owner, repo, namespace, ref);
        if (response == null) {
            return null;
        }
        JsonNode target = response.path("object");
        for (int depth = 0; depth < 8; depth++) {
            String type = target.path("type").asText();
            String sha = target.path("sha").asText();
            if (!sha.matches("[a-f0-9]{40}")) {
                break;
            }
            if ("commit".equals(type)) {
                return sha;
            }
            if (!"tag".equals(type)) {
                break;
            }
            JsonNode tag = get("/repos/{owner}/{repo}/git/tags/{sha}", owner, repo, sha);
            if (tag == null) {
                break;
            }
            target = tag.path("object");
        }
        throw new ServiceException(PlatformErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void requireRef(String ref) {
        if (
            ref.isBlank() ||
            ref.length() > 255 ||
            ref.startsWith("/") ||
            ref.endsWith("/") ||
            ref.contains("..") ||
            ref.contains("//") ||
            ref.codePoints().anyMatch(Character::isISOControl)
        ) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
        }
    }

    private JsonNode get(String path, Object... variables) {
        try {
            return client
                .get()
                .uri(path, variables)
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    if (status == 404) {
                        return null;
                    }
                    if (
                        status == 429 ||
                        (status == 403 &&
                            "0".equals(
                                response
                                    .getHeaders()
                                    .getFirst("X-RateLimit-Remaining")
                            ))
                    ) {
                        throw new ServiceException(
                            PlatformErrorCode.UPSTREAM_RATE_LIMITED
                        );
                    }
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new ServiceException(
                            PlatformErrorCode.UPSTREAM_UNAVAILABLE
                        );
                    }
                    JsonNode payload = response.bodyTo(JsonNode.class);
                    if (payload == null || !payload.isObject()) {
                        throw new ServiceException(
                            PlatformErrorCode.UPSTREAM_UNAVAILABLE
                        );
                    }
                    return payload;
                });
        } catch (RestClientException exception) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_UNAVAILABLE,
                exception
            );
        }
    }
}
