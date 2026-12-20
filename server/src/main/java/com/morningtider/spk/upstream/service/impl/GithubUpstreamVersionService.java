package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.GithubApiProbeDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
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
    private static final String VERSION_CORE =
        "v?([0-9]+)[.]([0-9]+)[.]([0-9]+)(?:[.]([0-9]+))?";
    private static final Pattern STABLE_VERSION = Pattern.compile(VERSION_CORE + "(?:-r([0-9]+))?");
    private static final Pattern RELEASE_VERSION = Pattern.compile(VERSION_CORE +
            "(?:-r([0-9]+)|-([A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*))?" +
            "(?:[+][A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)*)?");

    private final RestClient client = githubClient();
    private final ObjectMapper json = new ObjectMapper();
    // 发行说明可能传给外部翻译服务，匿名读取时不能复用认证响应。
    private final GithubRequests publicNotesRequests = new GithubRequests();
    private GithubRequests requests = new GithubRequests();
    private String identity = "";

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private GitCredentialService credentials;

    // 身份切换或密钥轮换时丢弃原来的缓存和限流窗口。状态中不存令牌。
    private synchronized GithubRequests scope(GitRepositoryAccessDto access) {
        String current = access == null ? "" : fingerprint(access.secret());
        if (!identity.equals(current)) {
            requests = new GithubRequests();
            identity = current;
        }
        requests.check();
        return requests;
    }

    private String fingerprint(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private GitRepositoryAccessDto access() {
        String id =
            settings == null
                ? null
                : settings.automation().services().githubCredentialId();
        return id == null ? null : credentials.resolveGithubApi(id);
    }

    /** 只向固定的官方用户接口发起请求。测试其他凭证时不切换调度器的缓存或退避状态。 */
    @Override
    public GithubApiProbeDto probeGithubApi(String id) {
        GitRepositoryAccessDto credential = credentials.resolveGithubApi(id);
        GithubRequests probe = id.equals(settings.automation().services().githubCredentialId())
            ? scope(credential)
            : new GithubRequests();
        try {
            return client
                .get()
                .uri("/user")
                .headers(headers -> authorize(headers, credential))
                .exchange((request, response) -> {
                    if (!githubResponseAvailable(response, probe)) {
                        throw new UpstreamException(UpstreamErrorCode.GITHUB_AUTH_FAILED);
                    }
                    JsonNode user = json.readTree(response.getBody().readNBytes(65536));
                    if (user == null || user.path("login").asText("").isBlank()) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    HttpHeaders headers = response.getHeaders();
                    Long reset = quota(headers, "X-RateLimit-Reset");
                    return new GithubApiProbeDto(credential
                            .username()
                            .equalsIgnoreCase(user.path("login").asText()),
                        quota(headers, "X-RateLimit-Limit"),
                        quota(headers, "X-RateLimit-Remaining"),
                        reset == null || reset > Long.MAX_VALUE / 1000
                            ? null
                            : reset * 1000);
                });
        } catch (ResourceAccessException failure) {
            throw new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                null);
        } catch (RestClientException failure) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private Long quota(HttpHeaders headers, String key) {
        String value = headers.getFirst(key);
        if (value == null) return null;
        try {
            long amount = Long.parseLong(value);
            return amount < 0 ? null : amount;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void authorize(HttpHeaders headers, GitRepositoryAccessDto access) {
        if (access != null) headers.setBearerAuth(access.secret());
    }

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
                UpstreamErrorCode.UPSTREAM_RATE_LIMITED.getCode().equals(code) ||
                UpstreamErrorCode.GITHUB_TEMPORARY.getCode().equals(code)) {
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
        GitRepositoryAccessDto access = access();
        GithubRequests scope = scope(access);
        try {
            return client
                .get()
                .uri("/repos/{owner}/{repo}/git/blobs/{sha}", owner, repo, sha)
                .headers(headers -> authorize(headers, access))
                .header(HttpHeaders.ACCEPT, "application/vnd.github.raw+json")
                .exchange((request, response) -> {
                    if (!githubResponseAvailable(response, scope)) {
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
        return new VersionTag(name, versionNumbers(matcher));
    }

    // 按生成的 SPK 版本保留数字段顺序。三段标签的 -r 修订号紧跟第三段。
    private static List<BigInteger> versionNumbers(Matcher match) {
        List<BigInteger> numbers = new ArrayList<>(5);
        for (int index = 1; index <= 5; index++) {
            String part = match.group(index);
            if (part != null) numbers.add(new BigInteger(part));
        }
        return numbers;
    }

    private record VersionTag(String name,
        List<BigInteger> version) implements Comparable<VersionTag> {
        @Override
        public int compareTo(VersionTag other) {
            int order = compareNumbers(other);
            return order == 0 ? name.compareTo(other.name) : order;
        }

        private int compareNumbers(VersionTag other) {
            return SpkVersion.compareParts(version, other.version);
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
        String suffix = match.group(6);
        return new ReleaseVersion(versionNumbers(match),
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
            int order = SpkVersion.compareParts(numbers, other.numbers);
            if (order != 0) return order;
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
        TaggedRelease release = taggedRelease(repository, tag, false);
        if (release == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        return releaseCandidate(release.owner(),
            release.repo(),
            release.data());
    }

    @Override
    public String releaseNotesByTag(String repository, String tag) {
        TaggedRelease release = taggedRelease(repository, tag, true);
        if (release == null) return "";
        JsonNode body = release.data().path("body");
        return body.isTextual() ? body.textValue() : "";
    }

    private record TaggedRelease(String owner, String repo, JsonNode data) {}

    // prettier-ignore
    private TaggedRelease taggedRelease(String repository
            , String tag
            , boolean publicNotes) {
        validate(repository, "TAG", tag, "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        JsonNode release = fetchPayload(JsonNodeType.OBJECT,
            publicNotes,
            "/repos/{owner}/{repo}/releases/tags/{tag}",
            owner,
            repo,
            tag);
        if (release == null ||
            release.path("draft").asBoolean() ||
            !tag.equals(release.path("tag_name").asText())) {
            return null;
        }
        return new TaggedRelease(owner, repo, release);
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
        return fetchPayload(expectedType, false, path, variables);
    }

    // prettier-ignore
    private JsonNode fetchPayload(JsonNodeType expectedType
            , boolean publicNotes
            , String path
            , Object... variables) {
        GitRepositoryAccessDto access = publicNotes ? null : access();
        GithubRequests scope = publicNotes ? publicNotesRequests : scope(access);
        if (publicNotes) scope.check();
        try {
            return client
                .get()
                .uri(path, variables)
                .headers(headers -> authorize(headers, access))
                .httpRequest(request -> {
                    GithubRequests.Cached cached = scope.cached(request.getURI());
                    if (cached != null) request
                        .getHeaders()
                        .setIfNoneMatch(cached.etag());
                })
                .exchange((request, response) -> {
                    URI uri = request.getURI();
                    byte[] bytes;
                    InputStream remainder = null;
                    if (response.getStatusCode().value() == 304) {
                        GithubRequests.Cached cached = scope.cached(uri);
                        if (cached == null ||
                            !cached
                                .etag()
                                .equals(request
                                        .getHeaders()
                                        .getFirst(HttpHeaders.IF_NONE_MATCH))) {
                            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                        }
                        bytes = cached.json();
                    } else {
                        if (!githubResponseAvailable(response, scope)) return null;
                        InputStream body = response.getBody();
                        bytes = body.readNBytes(GithubRequests.MAX_BYTES + 1);
                        if (bytes.length > GithubRequests.MAX_BYTES) {
                            if (publicNotes) {
                                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                            }
                            remainder = body;
                        }
                    }
                    JsonNode payload;
                    try {
                        payload =
                            remainder == null
                                ? json.readTree(bytes)
                                : json.readTree(new SequenceInputStream(new ByteArrayInputStream(bytes),
                                          remainder));
                    } catch (JsonProcessingException failure) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    if (payload == null || payload.getNodeType() != expectedType) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    if (response.getStatusCode().value() != 304) {
                        scope.save(uri, response.getHeaders().getETag(), bytes);
                    }
                    return payload;
                });
        } catch (ResourceAccessException exception) {
            throw new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                null);
        } catch (RestClientException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    private boolean githubResponseAvailable(ClientHttpResponse response,
        GithubRequests scope) throws IOException {
        int status = response.getStatusCode().value();
        if (status == 404) return false;
        HttpHeaders headers = response.getHeaders();
        boolean exhausted = "0".equals(headers.getFirst("X-RateLimit-Remaining"));
        if (status == 429 ||
            (status == 403 &&
                (exhausted ||
                    headers.containsKey(HttpHeaders.RETRY_AFTER) ||
                    new String(response.getBody().readNBytes(4096),
                        StandardCharsets.UTF_8).contains("secondary rate limit")))) {
            throw new UpstreamTransientException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED,
                scope.pause(headers));
        }
        if (status == 401 || status == 403) {
            throw new UpstreamException(UpstreamErrorCode.GITHUB_AUTH_FAILED);
        }
        if (status == 408 ||
            status == 500 ||
            status == 502 ||
            status == 503 ||
            status == 504) {
            throw new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                headers.containsKey(HttpHeaders.RETRY_AFTER)
                    ? GithubRequests.retryAfter(headers, Instant.now())
                    : null);
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (exhausted) scope.pause(headers);
        return true;
    }
}
