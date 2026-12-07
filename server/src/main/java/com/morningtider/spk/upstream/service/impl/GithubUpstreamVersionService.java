package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import java.io.IOException;
import java.math.BigInteger;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 通过 GitHub REST API 解析版本、发行附件及固定提交的文件。
 */
@Service
public class GithubUpstreamVersionService implements UpstreamVersionService {

    private static final Pattern REPOSITORY = Pattern.compile("https://github[.]com/([a-zA-Z0-9-]{1,39})/([a-zA-Z0-9_.-]{1,100})/?");

    private static final int TAGS_PER_PAGE = 100;
    private static final int TAG_PAGE_LIMIT = 10;
    private static final int MAX_SOURCE_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SOURCE_TREE_DEPTH = 16;
    private static final Pattern STABLE_VERSION = Pattern.compile("v?([0-9]+)[.]([0-9]+)[.]([0-9]+)(?:-r([0-9]+))?");

    private static final Pattern RELEASE_VERSION = Pattern.compile("v?([0-9]+)[.]([0-9]+)[.]([0-9]+)(?:-([A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*))?(?:[+][A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*)?");

    private final RestClient client = githubClient();
    private final AtomicReference<Instant> retryAt = new AtomicReference<>(Instant.EPOCH);

    // prettier-ignore
    @Override
    public UpstreamCandidateDto preview(String repository
            , String source
            , String ref
            , String fallbackBranch) {
        return preview(repository, source, ref, fallbackBranch, false);
    }

    @Override
    public UpstreamCandidateDto previewWithPrereleases(String repository,
        String source,
        String ref,
        String fallbackBranch) {
        return preview(repository, source, ref, fallbackBranch, true);
    }

    private UpstreamCandidateDto preview(String repository,
        String source,
        String ref,
        String fallbackBranch,
        boolean includePrereleases) {
        validate(repository, source, ref, fallbackBranch);
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        return switch (source) {
            case "RELEASE" -> release(owner, repo, ref, includePrereleases);
            case "LATEST_TAG" -> latestTag(owner, repo, ref);
            case "TAG" -> new UpstreamCandidateDto(source,
                ref,
                resolve(owner, repo, "tags", ref));
            case "BRANCH" -> new UpstreamCandidateDto(source,
                ref,
                resolve(owner, repo, "heads", ref));
            case "FALLBACK" -> fallback(owner,
                repo,
                ref,
                fallbackBranch,
                includePrereleases);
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
            case "RELEASE" -> {
                if (!ref.isEmpty() && !ref.matches("[a-zA-Z0-9_.-]{1,80}")) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                }
            }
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
            .version(HttpClient.Version.HTTP_1_1)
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

    SourceReference sourceReference(String repository, String commit) {
        Matcher address = REPOSITORY.matcher(repository);
        if (!address.matches() || !commit.matches("[a-f0-9]{40}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        String owner = address.group(1);
        String name = address.group(2).replaceFirst("[.]git$", "");
        JsonNode metadata = get("/repos/{owner}/{repo}/git/commits/{sha}",
            owner,
            name,
            commit);
        if (metadata == null || !commit.equals(metadata.path("sha").asText())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
        String tree = metadata.path("tree").path("sha").asText();
        String mtime = metadata.path("committer").path("date").asText();
        if (!tree.matches("[a-f0-9]{40}") ||
            !mtime.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return new SourceReference(owner, name, commit, tree, mtime);
    }

    record SourceReference(String owner,
        String repository,
        String commit,
        String tree,
        String mtime) {}

    Optional<byte[]> trySourceFile(String repository,
        String commit,
        String name) {
        Matcher address = REPOSITORY.matcher(repository);
        String[] parts = name.split("/");
        if (!address.matches() || parts.length > MAX_SOURCE_TREE_DEPTH) {
            return Optional.empty();
        }
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        try {
            JsonNode entry = sourceTreeEntry(owner, repo, commit, parts);
            String mode = entry.path("mode").asText();
            JsonNode size = entry.path("size");
            if (!"blob".equals(entry.path("type").asText()) ||
                !List.of("100644", "100755").contains(mode) ||
                !size.isIntegralNumber() ||
                !size.canConvertToInt() ||
                size.intValue() < 0 ||
                size.intValue() > MAX_SOURCE_FILE_BYTES) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
            }
            String sha = entry.path("sha").asText();
            byte[] bytes = getSourceBlob(owner, repo, sha, size.intValue());
            if (bytes.length != size.intValue() || !sha.equals(blobSha(bytes))) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
            }
            return Optional.of(bytes);
        } catch (UpstreamException exception) {
            String code = exception.getErrorCode();
            if (UpstreamErrorCode.UPSTREAM_UNAVAILABLE.getCode().equals(code) ||
                UpstreamErrorCode.UPSTREAM_RATE_LIMITED.getCode().equals(code)) {
                return Optional.empty();
            }
            throw exception;
        }
    }

    private JsonNode sourceTreeEntry(String owner,
        String repo,
        String commit,
        String[] parts) {
        String tree = commit;
        JsonNode entry = null;
        for (int index = 0; index < parts.length; index++) {
            JsonNode listing = get("/repos/{owner}/{repo}/git/trees/{sha}",
                owner,
                repo,
                tree);
            if (listing == null ||
                listing.path("truncated").asBoolean() ||
                !listing.path("tree").isArray()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
            }
            entry = fileAtPath(listing.path("tree"), parts[index]);
            tree = entry.path("sha").asText();
            if (!tree.matches("[a-f0-9]{40}") ||
                (index + 1 < parts.length &&
                    (!"tree".equals(entry.path("type").asText()) ||
                        !"040000".equals(entry.path("mode").asText())))) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
            }
        }
        return entry;
    }

    private JsonNode fileAtPath(JsonNode entries, String name) {
        for (JsonNode entry : entries) {
            if (name.equals(entry.path("path").asText())) {
                return entry;
            }
        }
        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
    }

    private byte[] getSourceBlob(String owner,
        String repo,
        String sha,
        int size) {
        try {
            return client
                .get()
                .uri("/repos/{owner}/{repo}/git/blobs/{sha}", owner, repo, sha)
                .header(HttpHeaders.ACCEPT, "application/vnd.github.raw+json")
                .exchange((request, response) -> {
                    if (!githubResponseAvailable(response)) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    return response.getBody().readNBytes(size + 1);
                });
        } catch (RestClientException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    private static String blobSha(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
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

    private static VersionTag versionTag(String name, String prefix) {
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
            int order = compareNumbers(other);
            return order == 0 ? name.compareTo(other.name) : order;
        }

        private int compareNumbers(VersionTag other) {
            for (int index = 0; index < version.size(); index++) {
                int order = version
                    .get(index)
                    .compareTo(other.version.get(index));
                if (order != 0) {
                    return order;
                }
            }
            return 0;
        }
    }

    private JsonNode highestRelease(String owner,
        String repo,
        String prefix,
        boolean includePrereleases) {
        JsonNode selected = null;
        ReleaseVersion best = null;
        for (int page = 1; page <= TAG_PAGE_LIMIT; page++) {
            JsonNode releases = getPayload(JsonNodeType.ARRAY,
                "/repos/{owner}/{repo}/releases?per_page={perPage}&page={page}",
                owner,
                repo,
                TAGS_PER_PAGE,
                page);
            if (releases == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            for (JsonNode candidate : releases) {
                String tag = candidate.path("tag_name").asText();
                boolean prerelease = candidate.path("prerelease").asBoolean();
                if (!tag.startsWith(prefix) ||
                    candidate.path("draft").asBoolean() ||
                    (prerelease && !includePrereleases)) {
                    continue;
                }
                ReleaseVersion version = releaseVersion(tag.substring(prefix.length()),
                    prerelease);
                if (version == null) {
                    continue;
                }
                if (best == null || version.compareTo(best) > 0) {
                    best = version;
                    selected = candidate;
                }
            }
            if (releases.size() < TAGS_PER_PAGE) {
                return selected;
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private static ReleaseVersion releaseVersion(String tag,
        boolean prerelease) {
        if (tag.length() > 255) {
            return null;
        }
        Matcher match = RELEASE_VERSION.matcher(tag);
        if (!match.matches()) {
            return null;
        }
        String suffix = match.group(4);
        return new ReleaseVersion(List.of(new BigInteger(match.group(1)),
                new BigInteger(match.group(2)),
                new BigInteger(match.group(3))),
            suffix == null ? List.of() : List.of(suffix.split("[.]")),
            prerelease);
    }

    static boolean isVersionDecrease(String source,
        String prefix,
        String previous,
        String next) {
        if ("RELEASE".equals(source)) {
            if (!previous.startsWith(prefix) || !next.startsWith(prefix)) {
                return false;
            }
            ReleaseVersion before = releaseVersion(previous.substring(prefix.length()),
                false);
            ReleaseVersion after = releaseVersion(next.substring(prefix.length()),
                false);
            return (before != null && after != null && after.compareTo(before) < 0);
        }
        if ("TAG".equals(source)) {
            VersionTag before = versionTag(previous, prefix);
            VersionTag after = versionTag(next, prefix);
            return (before != null &&
                after != null &&
                after.compareNumbers(before) < 0);
        }
        return false;
    }

    private record ReleaseVersion(List<BigInteger> numbers,
        List<String> suffix,
        boolean prerelease) implements Comparable<ReleaseVersion> {
        @Override
        public int compareTo(ReleaseVersion other) {
            for (int index = 0; index < numbers.size(); index++) {
                int result = numbers
                    .get(index)
                    .compareTo(other.numbers.get(index));
                if (result != 0) return result;
            }
            boolean stable = suffix.isEmpty() && !prerelease;
            boolean otherStable = other.suffix.isEmpty() && !other.prerelease;
            if (stable != otherStable) return Boolean.compare(stable,
                otherStable);
            for (int index = 0;
                index < Math.min(suffix.size(), other.suffix.size());
                index++) {
                String left = suffix.get(index);
                String right = other.suffix.get(index);
                boolean leftNumeric = left.matches("[0-9]+");
                boolean rightNumeric = right.matches("[0-9]+");
                int result =
                    leftNumeric && rightNumeric
                        ? new BigInteger(left).compareTo(new BigInteger(right))
                        : leftNumeric != rightNumeric
                          ? Boolean.compare(rightNumeric, leftNumeric)
                          : left.compareTo(right);
                if (result != 0) return result;
            }
            return Integer.compare(suffix.size(), other.suffix.size());
        }
    }

    private UpstreamCandidateDto release(String owner,
        String repo,
        String prefix,
        boolean includePrereleases) {
        if (includePrereleases || !prefix.isEmpty()) {
            return releaseCandidate(owner,
                repo,
                highestRelease(owner, repo, prefix, includePrereleases));
        }
        JsonNode release = get("/repos/{owner}/{repo}/releases/latest",
            owner,
            repo);
        if (release == null) {
            if (get("/repos/{owner}/{repo}", owner, repo) == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        return releaseCandidate(owner, repo, release);
    }

    @Override
    public UpstreamCandidateDto releaseByTag(String repository, String tag) {
        validate(repository, "TAG", tag, "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        JsonNode release = get("/repos/{owner}/{repo}/releases/tags/{tag}",
            owner,
            repo,
            tag);
        if (release == null ||
            release.path("draft").asBoolean() ||
            !tag.equals(release.path("tag_name").asText())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        return releaseCandidate(owner, repo, release);
    }

    private UpstreamCandidateDto releaseCandidate(String owner,
        String repo,
        JsonNode release) {
        if (release == null) {
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        String tag = release.path("tag_name").asText();
        if (tag.isBlank()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return new UpstreamCandidateDto("RELEASE",
            tag,
            resolve(owner, repo, "tags", tag),
            releaseAssets(owner, repo, release.path("assets")));
    }

    /**
     * 提取 GitHub 提供的公开发行附件，保留上游摘要供人工校验。
     */
    private List<UpstreamAssetDto> releaseAssets(String owner,
        String repo,
        JsonNode assets) {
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
            String id = asset.path("id").asText("");
            String apiDownloadUrl = id.matches("[1-9][0-9]{0,18}")
                ? "https://api.github.com/repos/" +
                  owner +
                  "/" +
                  repo +
                  "/releases/assets/" +
                  id
                : null;
            result.add(new UpstreamAssetDto(name,
                    size,
                    asset.path("digest").asText(null),
                    url,
                    id + asset.path("updated_at").asText(""),
                    apiDownloadUrl));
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
            , String branch
            , boolean includePrereleases) {
        UpstreamCandidateDto formalRelease = release(owner, repo, "", includePrereleases);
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
                    if (!githubResponseAvailable(response)) {
                        return null;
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

    private boolean githubResponseAvailable(ClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        if (status == 404) {
            return false;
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
        return true;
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
