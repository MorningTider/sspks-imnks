package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import java.math.BigInteger;
import java.net.http.HttpClient;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 仅访问 GitHub REST API，解析正式发行版、版本标签或分支。
 */
@Service
public class GithubUpstreamVersionService implements UpstreamVersionService {

    private static final Pattern REPOSITORY = Pattern.compile("https://github[.]com/([a-zA-Z0-9-]{1,39})/([a-zA-Z0-9_.-]{1,100})/?");

    private static final int TAGS_PER_PAGE = 100;
    private static final int TAG_PAGE_LIMIT = 10;
    private static final Pattern STABLE_VERSION = Pattern.compile("v?([0-9]+)[.]([0-9]+)[.]([0-9]+)(?:-r([0-9]+))?");

    private final RestClient client = githubClient();
    private final AtomicReference<Instant> retryAt = new AtomicReference<>(Instant.EPOCH);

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
            case "LATEST_TAG" -> latestTag(owner, repo, ref);
            case "TAG" -> new UpstreamCandidateDto(source,
                ref,
                resolve(owner, repo, "tags", ref));
            case "BRANCH" -> new UpstreamCandidateDto(source,
                ref,
                resolve(owner, repo, "heads", ref));
            case "FALLBACK" -> fallback(owner, repo, ref, fallbackBranch);
            default -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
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
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        String repo = address.group(2).replaceFirst("[.]git$", "");
        if (repo.isEmpty() || ".".equals(repo) || "..".equals(repo)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        switch (source) {
            case "RELEASE" -> { }
            case "TAG", "BRANCH" -> requireRef(ref);
            case "LATEST_TAG" -> {
                if (!ref.isBlank() && !ref.matches("[a-zA-Z0-9_.-]{1,80}")) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                }
            }
            case "FALLBACK" -> {
                if (ref.isBlank() && fallbackBranch.isBlank()) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                }
                if (!ref.isBlank()) requireRef(ref);
                if (!fallbackBranch.isBlank()) requireRef(fallbackBranch);
            }
            default -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
    }

    @Override
    public boolean isFastForward(String repository,
        String previous,
        String current) {
        validate(repository, "RELEASE", "", "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        JsonNode comparison = get("/repos/{owner}/{repo}/compare/{base}...{head}?per_page=1",
            address.group(1),
            address.group(2).replaceFirst("[.]git$", ""),
            previous,
            current);
        String status =
            comparison == null ? "" : comparison.path("status").asText();
        return switch (status) {
            case "ahead", "identical" -> true;
            case "behind", "diverged" -> false;
            default -> throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        };
    }

    private static RestClient githubClient() {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder()
            .requestFactory(factory)
            .baseUrl("https://api.github.com")
            .defaultHeader("Accept", "application/vnd.github+json")
            .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
            .build();
    }

    private UpstreamCandidateDto latestTag(String owner,
        String repo,
        String prefix) {
        VersionTag selected = null;
        for (int page = 1; page <= TAG_PAGE_LIMIT; page++) {
            JsonNode tags = getPayload(JsonNodeType.ARRAY,
                "/repos/{owner}/{repo}/tags?per_page={perPage}&page={page}",
                owner,
                repo,
                TAGS_PER_PAGE,
                page);
            if (tags == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            for (JsonNode entry : tags) {
                VersionTag tag = versionTag(entry.path("name").asText(),
                    prefix);
                if (tag != null &&
                    (selected == null || tag.compareTo(selected) > 0)) {
                    selected = tag;
                }
            }
            if (tags.size() < TAGS_PER_PAGE) {
                return selected == null
                    ? new UpstreamCandidateDto("TAG", null, null)
                    : new UpstreamCandidateDto("TAG",
                          selected.name(),
                          resolve(owner, repo, "tags", selected.name()));
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_TAG_SCAN_LIMIT);
    }

    private VersionTag versionTag(String name, String prefix) {
        if (name.length() > 255 || !name.startsWith(prefix)) {
            return null;
        }
        Matcher matcher = STABLE_VERSION.matcher(name.substring(prefix.length()));
        if (!matcher.matches()) {
            return null;
        }
        return new VersionTag(name,
            List.of(new BigInteger(matcher.group(1)),
                new BigInteger(matcher.group(2)),
                new BigInteger(matcher.group(3)),
                matcher.group(4) == null
                    ? BigInteger.ZERO
                    : new BigInteger(matcher.group(4))));
    }

    private record VersionTag(String name,
        List<BigInteger> version) implements Comparable<VersionTag> {
        @Override
        public int compareTo(VersionTag other) {
            for (int index = 0; index < version.size(); index++) {
                int order = version
                    .get(index)
                    .compareTo(other.version.get(index));
                if (order != 0) {
                    return order;
                }
            }
            return name.compareTo(other.name);
        }
    }

    private UpstreamCandidateDto release(String owner, String repo) {
        JsonNode release = get("/repos/{owner}/{repo}/releases/latest",
            owner,
            repo);
        if (release == null) {
            if (get("/repos/{owner}/{repo}", owner, repo) == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        String tag = release.path("tag_name").asText();
        if (tag.isBlank()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return new UpstreamCandidateDto("RELEASE",
            tag,
            resolve(owner, repo, "tags", tag),
            releaseAssets(release.path("assets")));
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
            if (name.isBlank() ||
                size < 0 ||
                !url.matches("https://github[.]com/[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+/releases/download/[^\\s]+")) {
                continue;
            }
            result.add(new UpstreamAssetDto(name,
                    size,
                    asset.path("digest").asText(null),
                    url));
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
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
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
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void requireRef(String ref) {
        if (ref.isBlank() ||
            ref.length() > 255 ||
            ref.startsWith("/") ||
            ref.endsWith("/") ||
            ref.contains("..") ||
            ref.contains("//") ||
            ref.codePoints().anyMatch(Character::isISOControl)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
    }

    private JsonNode get(String path, Object... variables) {
        return getPayload(JsonNodeType.OBJECT, path, variables);
    }

    private JsonNode getPayload(JsonNodeType expectedType,
        String path,
        Object... variables) {
        if (Instant.now().isBefore(retryAt.get())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED);
        }
        try {
            return client
                .get()
                .uri(path, variables)
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    if (status == 404) {
                        return null;
                    }
                    HttpHeaders headers = response.getHeaders();
                    if (status == 429 ||
                        (status == 403 &&
                            ("0".equals(headers.getFirst("X-RateLimit-Remaining")) ||
                                headers.containsKey(HttpHeaders.RETRY_AFTER)))) {
                        rememberRateLimit(headers);
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED);
                    }
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    JsonNode payload = response.bodyTo(JsonNode.class);
                    if (payload == null || payload.getNodeType() != expectedType) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    return payload;
                });
        } catch (RestClientException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    /**
     * 共享 GitHub 限流时间，供定时、手动检测和临时预览复用。
     */
    private void rememberRateLimit(HttpHeaders headers) {
        Instant now = Instant.now();
        Instant next = now.plusSeconds(60);
        String delay = headers.getFirst(HttpHeaders.RETRY_AFTER);
        String reset = headers.getFirst("X-RateLimit-Reset");
        try {
            if (delay != null) {
                next = now.plusSeconds(Math.max(0, Long.parseLong(delay)));
            } else if (reset != null &&
                "0".equals(headers.getFirst("X-RateLimit-Remaining"))) {
                Instant window = Instant.ofEpochSecond(Long.parseLong(reset));
                if (window.isAfter(now)) {
                    next = window;
                }
            }
        } catch (NumberFormatException
            | DateTimeException
            | ArithmeticException exception) {
            // 非法响应头沿用默认退避时间。
        }
        retryAt.accumulateAndGet(next, (previous, candidate) ->
            previous.isAfter(candidate) ? previous : candidate);
    }
}
