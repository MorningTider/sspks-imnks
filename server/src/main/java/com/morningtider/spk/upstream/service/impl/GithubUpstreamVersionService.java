package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.ServicePolicy;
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
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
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
    private static final int MAX_METADATA_BYTES = 32 * 1024 * 1024;
    private static final Pattern LINK_REL = Pattern.compile("(?i)>\\s*;\\s*rel=\"(next|prev|first|last)\"");
    private final RestClient client = githubClient(Proxy.NO_PROXY,
        ServicePolicy.DEFAULT_GITHUB_TIMEOUT);
    private final LinkedHashMap<ClientKey, RestClient> routedClients =
        new LinkedHashMap<>(8, 0.75f, true);

    @Resource
    private NetworkRoutes networkRoutes;

    private record ClientKey(Proxy route, int seconds) {}

    // 每次请求均解析当前授权，不从连接池推断可用出口。上限为主出口和五个备用。
    synchronized RestClient clientFor(Proxy route, int seconds) {
        if (route == Proxy.NO_PROXY &&
            seconds == ServicePolicy.DEFAULT_GITHUB_TIMEOUT) return client;
        ClientKey key = new ClientKey(route, seconds);
        RestClient selected = routedClients.computeIfAbsent(key, item ->
            githubClient(item.route(), item.seconds()));
        if (routedClients.size() > 6) routedClients.pollFirstEntry();
        return selected;
    }

    private <T> T query(GithubRequests scope,
        BiFunction<Proxy, RestClient, T> action) {
        List<Proxy> routes =
            networkRoutes == null
                ? List.of(Proxy.NO_PROXY)
                : networkRoutes.githubRoutes();
        int seconds =
            networkRoutes == null
                ? ServicePolicy.DEFAULT_GITHUB_TIMEOUT
                : networkRoutes.githubTimeoutSeconds();
        try {
            return scope.read(routes, route ->
                action.apply(route, clientFor(route, seconds)));
        } catch (RestClientException failure) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                failure);
        }
    }

    private final ObjectMapper json = new ObjectMapper();
    // 发行说明可能传给外部翻译服务，匿名读取时不能复用认证响应。
    private final GithubRequests publicNotesRequests = new GithubRequests();
    private final LinkedHashMap<String, GithubRequests> identities =
        new LinkedHashMap<>(16, 0.75f, true);

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private GitCredentialService credentials;

    // 同时运行的项目按认证身份隔离 ETag 和退避窗口，不缓存令牌。
    private synchronized GithubRequests scope(GitRepositoryAccessDto access) {
        String key = access == null ? "" : fingerprint(access.secret());
        GithubRequests requests = identities.computeIfAbsent(key, ignored ->
            new GithubRequests());
        if (identities.size() > 8) identities.pollFirstEntry();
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

    private GitRepositoryAccessDto access(String projectCredential) {
        return projectCredential == null
            ? access()
            : credentials.resolveGithubApi(projectCredential);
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
        return query(probe, (route, transport) ->
            transport
                .get()
                .uri("/user")
                .headers(headers -> authorize(headers, credential))
                .exchange((request, response) -> {
                    if (!githubResponseAvailable(response, probe)) {
                        throw new UpstreamException(UpstreamErrorCode.GITHUB_AUTH_FAILED);
                    }
                    JsonNode user = GithubBody.read(response, 65536).json(json,
                        65536,
                        JsonNodeType.OBJECT);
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
                }));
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
        headers.set(HttpHeaders.ACCEPT_ENCODING, "gzip");
        if (access != null) headers.setBearerAuth(access.secret());
    }

    // prettier-ignore
    @Override
    public UpstreamCandidateDto preview(String repository
            , String source
            , String ref
            , String fallbackBranch) {
        return preview(repository, source, ref, fallbackBranch, false, null);
    }

    @Override
    public UpstreamCandidateDto previewWithPrereleases(String repository,
        String source,
        String ref,
        String fallbackBranch) {
        return preview(repository, source, ref, fallbackBranch, true, null);
    }

    @Override
    public UpstreamCandidateDto preview(String repository,
        String source,
        String ref,
        String fallbackBranch,
        boolean includePrereleases,
        String githubCredentialId) {
        // DEFAULT_BRANCH 仅用于预览，不作为动态分支写入项目。
        boolean defaultBranch = "DEFAULT_BRANCH".equals(source);
        validate(repository,
            defaultBranch ? "RELEASE" : source,
            ref,
            fallbackBranch);
        GitRepositoryAccessDto auth = access(githubCredentialId);
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        if (defaultBranch) {
            JsonNode project = get(auth, "/repos/{owner}/{repo}", owner, repo);
            String branch =
                project == null
                    ? ""
                    : project.path("default_branch").asText("");
            if (branch.isBlank()) return new UpstreamCandidateDto("BRANCH",
                null,
                null);
            requireRef(branch);
            String sha = resolveIfPresent(auth, owner, repo, "heads", branch);
            return new UpstreamCandidateDto("BRANCH",
                sha == null ? null : branch,
                sha);
        }
        return switch (source) {
            case "RELEASE" -> release(auth,
                owner,
                repo,
                ref,
                includePrereleases);
            case "LATEST_TAG" -> latestTag(auth, owner, repo, ref);
            case "TAG" -> new UpstreamCandidateDto(source,
                ref,
                resolve(auth, owner, repo, "tags", ref));
            case "BRANCH" -> new UpstreamCandidateDto(source,
                ref,
                resolve(auth, owner, repo, "heads", ref));
            case "FALLBACK" -> fallback(auth,
                owner,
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
        return isFastForward(repository, previous, current, null);
    }

    @Override
    public boolean isFastForward(String repository,
        String previous,
        String current,
        String githubCredentialId) {
        validate(repository, "RELEASE", "", "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        JsonNode comparison = get(access(githubCredentialId),
            "/repos/{owner}/{repo}/compare/{base}...{head}?per_page=1",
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

    private static RestClient githubClient(Proxy route, int seconds) {
        HttpClient.Builder builder = HttpClient.newBuilder();
        builder.proxy(ProxySelector.of((InetSocketAddress) route.address()));
        HttpClient http = builder
            .connectTimeout(Duration.ofSeconds(Math.min(8, seconds)))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(seconds));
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
        JsonNode metadata = get(access(),
            "/repos/{owner}/{repo}/git/commits/{sha}",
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
            byte[] bytes = getSourceBlob(owner, repo, sha);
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
            JsonNode listing = get(access(),
                "/repos/{owner}/{repo}/git/trees/{sha}",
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

    private byte[] getSourceBlob(String owner, String repo, String sha) {
        GitRepositoryAccessDto access = access();
        GithubRequests scope = scope(access);
        return query(scope, (route, transport) ->
            transport
                .get()
                .uri("/repos/{owner}/{repo}/git/blobs/{sha}", owner, repo, sha)
                .headers(headers -> authorize(headers, access))
                .header(HttpHeaders.ACCEPT, "application/vnd.github.raw+json")
                .exchange((request, response) -> {
                    if (!githubResponseAvailable(response, scope)) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
                    }
                    return GithubBody.read(response,
                        MAX_SOURCE_FILE_BYTES).decoded(MAX_SOURCE_FILE_BYTES);
                }));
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

    private UpstreamCandidateDto latestTag(GitRepositoryAccessDto auth,
        String owner,
        String repo,
        String prefix) {
        GitVersions.VersionTag selected = null;
        for (int page = 1; page <= TAG_PAGE_LIMIT; page++) {
            Page current = fetchPage(auth,
                JsonNodeType.ARRAY,
                false,
                "/repos/{owner}/{repo}/tags?per_page={perPage}&page={page}",
                owner,
                repo,
                TAGS_PER_PAGE,
                page);
            JsonNode tags = current.payload();
            if (tags == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            for (JsonNode entry : tags) {
                GitVersions.VersionTag tag = GitVersions.versionTag(entry.path("name").asText(),
                    prefix);
                if (tag != null &&
                    (selected == null || tag.compareTo(selected) > 0)) {
                    selected = tag;
                }
            }
            if (!current.more()) {
                return selected == null
                    ? new UpstreamCandidateDto("TAG", null, null)
                    : new UpstreamCandidateDto("TAG",
                          selected.name(),
                          resolve(auth, owner, repo, "tags", selected.name()));
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_TAG_SCAN_LIMIT);
    }

    private JsonNode highestRelease(GitRepositoryAccessDto auth,
        String owner,
        String repo,
        String prefix,
        boolean includePrereleases) {
        JsonNode selected = null;
        GitVersions.ReleaseVersion best = null;
        for (int page = 1; page <= TAG_PAGE_LIMIT; page++) {
            Page current = fetchPage(auth,
                JsonNodeType.ARRAY,
                false,
                "/repos/{owner}/{repo}/releases?per_page={perPage}&page={page}",
                owner,
                repo,
                TAGS_PER_PAGE,
                page);
            JsonNode releases = current.payload();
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
                GitVersions.ReleaseVersion version = GitVersions.releaseVersion(tag.substring(prefix.length()),
                    prerelease);
                if (version == null) {
                    continue;
                }
                if (best == null || version.compareTo(best) > 0) {
                    best = version;
                    selected = candidate;
                }
            }
            if (!current.more()) {
                return selected;
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
    }

    static boolean isVersionDecrease(String source,
        String prefix,
        String previous,
        String next) {
        return GitVersions.isVersionDecrease(source, prefix, previous, next);
    }

    private UpstreamCandidateDto release(GitRepositoryAccessDto auth,
        String owner,
        String repo,
        String prefix,
        boolean includePrereleases) {
        if (includePrereleases || !prefix.isEmpty()) {
            return releaseCandidate(auth,
                owner,
                repo,
                highestRelease(auth, owner, repo, prefix, includePrereleases));
        }
        JsonNode release = get(auth,
            "/repos/{owner}/{repo}/releases/latest",
            owner,
            repo);
        if (release == null) {
            if (get(auth, "/repos/{owner}/{repo}", owner, repo) == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
            }
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        return releaseCandidate(auth, owner, repo, release);
    }

    @Override
    public UpstreamCandidateDto releaseByTag(String repository, String tag) {
        return releaseByTag(repository, tag, null);
    }

    @Override
    public UpstreamCandidateDto releaseByTag(String repository,
        String tag,
        String githubCredentialId) {
        GitRepositoryAccessDto auth = access(githubCredentialId);
        TaggedRelease release = taggedRelease(auth, repository, tag, false);
        if (release == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        return releaseCandidate(auth,
            release.owner(),
            release.repo(),
            release.data());
    }

    @Override
    public UpstreamCandidateDto stableRelease(String repository,
        String tag,
        String commit,
        String githubCredentialId) {
        GitRepositoryAccessDto auth = access(githubCredentialId);
        TaggedRelease release = taggedRelease(auth, repository, tag, false);
        if (release == null ||
            !release.data().path("prerelease").isBoolean() ||
            release.data().path("prerelease").asBoolean()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        UpstreamCandidateDto candidate = releaseCandidate(auth,
            release.owner(),
            release.repo(),
            release.data());
        if (!commit.equals(candidate.commitSha())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        return candidate;
    }

    @Override
    public String releaseNotesByTag(String repository, String tag) {
        TaggedRelease release = taggedRelease(null, repository, tag, true);
        if (release == null) return "";
        JsonNode body = release.data().path("body");
        return body.isTextual() ? body.textValue() : "";
    }

    @Override
    public String publicCommitTitle(String repository, String commit) {
        if (commit == null || !commit.matches("[a-f0-9]{40}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        validate(repository, "BRANCH", commit, "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        JsonNode metadata = fetchPayload(null,
            JsonNodeType.OBJECT,
            true,
            "/repos/{owner}/{repo}/git/commits/{sha}",
            address.group(1),
            address.group(2).replaceFirst("[.]git$", ""),
            commit);
        if (metadata == null ||
            !commit.equals(metadata.path("sha").asText()) ||
            !metadata.path("message").isTextual()) return "";
        return metadata.path("message").textValue().split("\\R", 2)[0];
    }

    private record TaggedRelease(String owner, String repo, JsonNode data) {}

    // prettier-ignore
    private TaggedRelease taggedRelease(GitRepositoryAccessDto auth
            , String repository
            , String tag
            , boolean publicNotes) {
        validate(repository, "TAG", tag, "");
        Matcher address = REPOSITORY.matcher(repository.strip());
        address.matches();
        String owner = address.group(1);
        String repo = address.group(2).replaceFirst("[.]git$", "");
        JsonNode release = fetchPayload(auth, JsonNodeType.OBJECT,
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

    private UpstreamCandidateDto releaseCandidate(GitRepositoryAccessDto auth,
        String owner,
        String repo,
        JsonNode release) {
        if (release == null) {
            return new UpstreamCandidateDto("RELEASE", null, null);
        }
        String tag = release.path("tag_name").asText();
        if (tag.isBlank()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE).atPhase("发行记录缺少标签");
        }
        return new UpstreamCandidateDto("RELEASE",
            tag,
            resolve(auth, owner, repo, "tags", tag),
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
            if ((asset.has("state") &&
                    !"uploaded".equals(asset.path("state").asText())) ||
                name.isBlank() ||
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
    private UpstreamCandidateDto fallback(GitRepositoryAccessDto auth, String owner
            , String repo
            , String tag
            , String branch
            , boolean includePrereleases) {
        UpstreamCandidateDto formalRelease = release(auth, owner, repo, "", includePrereleases);
        if (formalRelease.commitSha() != null) {
            return formalRelease;
        }
        if (!tag.isBlank()) {
            String sha = resolveIfPresent(auth, owner, repo, "tags", tag);
            if (sha != null) {
                return new UpstreamCandidateDto("TAG", tag, sha);
            }
        }
        if (!branch.isBlank()) {
            String sha = resolveIfPresent(auth, owner, repo, "heads", branch);
            if (sha != null) {
                return new UpstreamCandidateDto("BRANCH", branch, sha);
            }
        }
        return new UpstreamCandidateDto("FALLBACK", null, null);
    }

    // prettier-ignore
    private String resolve(GitRepositoryAccessDto auth, String owner
            , String repo
            , String namespace
            , String ref) {
        String sha = resolveIfPresent(auth, owner, repo, namespace, ref);
        if (sha == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        return sha;
    }

    // prettier-ignore
    private String resolveIfPresent(GitRepositoryAccessDto auth, String owner
            , String repo
            , String namespace
            , String ref) {
        JsonNode response = get(auth, "/repos/{owner}/{repo}/git/ref/{namespace}/{ref}", owner, repo, namespace, ref);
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
            JsonNode tag = get(auth, "/repos/{owner}/{repo}/git/tags/{sha}", owner, repo, sha);
            if (tag == null) {
                break;
            }
            target = tag.path("object");
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE).atPhase("引用指向无效提交或标签链过深");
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

    private JsonNode get(GitRepositoryAccessDto auth,
        String path,
        Object... variables) {
        return fetchPayload(auth, JsonNodeType.OBJECT, false, path, variables);
    }

    private record Page(JsonNode payload, boolean more) {}

    private JsonNode fetchPayload(GitRepositoryAccessDto access,
        JsonNodeType expectedType,
        boolean publicNotes,
        String path,
        Object... variables) {
        return fetchPage(access,
            expectedType,
            publicNotes,
            path,
            variables).payload();
    }

    private Page fetchPage(GitRepositoryAccessDto access,
        JsonNodeType expectedType,
        boolean publicNotes,
        String path,
        Object... variables) {
        GithubRequests scope = publicNotes
            ? publicNotesRequests
            : scope(access);
        int limit = publicNotes ? GithubRequests.MAX_BYTES : MAX_METADATA_BYTES;
        try {
            return query(scope, (route, transport) ->
                transport
                    .get()
                    .uri(path, variables)
                    .headers(headers -> authorize(headers, access))
                    .httpRequest(request -> {
                        GithubRequests.Cached cached = scope.cached(new GithubRequests.Key(route, request.getURI()));
                        if (cached != null) request
                            .getHeaders()
                            .setIfNoneMatch(cached.etag());
                    })
                    .exchange((request, response) ->
                        readPage(scope,
                            route,
                            request,
                            response,
                            limit,
                            expectedType)));
        } catch (UpstreamException failure) {
            throw failure.atPhase(queryPhase(path));
        }
    }

    static String queryPhase(String path) {
        if (path.contains("/assets")) return "GitHub 发行附件";
        if (path.contains("/releases")) return "GitHub 发行记录";
        if (path.contains("/git/ref")) return "GitHub 引用解析";
        if (path.contains("/tags")) return "GitHub 标签查询";
        if (path.contains("/commits") || path.contains("/compare")) return "GitHub 提交查询";
        if (path.contains("/contents") || path.contains("/git/trees")) return "GitHub 文件查询";
        return "GitHub 仓库查询";
    }

    private Page readPage(GithubRequests scope,
        Proxy route,
        HttpRequest request,
        ClientHttpResponse response,
        int limit,
        JsonNodeType expectedType) throws IOException {
        GithubRequests.Key key = new GithubRequests.Key(route,
            request.getURI());
        HttpHeaders headers = response.getHeaders();
        if (response.getStatusCode().value() == 304) {
            GithubRequests.Cached cached = scope.cached(key);
            if (cached == null ||
                !cached
                    .etag()
                    .equals(request.getHeaders().getFirst(HttpHeaders.IF_NONE_MATCH)) ||
                (headers.getETag() != null &&
                    !sameValidator(cached.etag(), headers.getETag()))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE);
            }
            if ("0".equals(headers.getFirst("X-RateLimit-Remaining"))) scope.pause(headers);
            JsonNode payload = cached.body().json(json, limit, expectedType);
            // 304 仅确认本页正文。整页之后可能出现新页，若没有 Link 则继续探测。
            boolean more =
                payload.isArray() &&
                more(headers, cached.more() || payload.size() >= TAGS_PER_PAGE);
            return new Page(payload, more);
        }
        if (!githubResponseAvailable(response, scope)) {
            scope.save(key, null);
            return new Page(null, false);
        }
        GithubBody body = GithubBody.read(response, limit);
        JsonNode payload = body.json(json, limit, expectedType);
        boolean more =
            payload.isArray() && more(headers, payload.size() >= TAGS_PER_PAGE);
        scope.save(key,
            new GithubRequests.Cached(headers.getETag(), body, more));
        return new Page(payload, more);
    }

    // If-None-Match 使用弱比较。压缩响应和 304 可能仅在 W/ 前缀上不同。
    private static boolean sameValidator(String sent, String received) {
        if (sent.equals(received)) return true;
        String strong = sent.startsWith("W/") ? received : sent;
        String weak = sent.startsWith("W/") ? sent : received;
        return (strong.startsWith("\"") &&
            strong.endsWith("\"") &&
            weak.equals("W/" + strong));
    }

    // Link 用于识别整页结尾，不跟随上游提供的地址。未给出分页信息时仍按条数继续扫描。
    private boolean more(HttpHeaders headers, boolean fallback) {
        boolean previous = false;
        for (String link : headers.getOrEmpty(HttpHeaders.LINK)) {
            Matcher rel = LINK_REL.matcher(link);
            while (rel.find()) {
                if ("next".equalsIgnoreCase(rel.group(1))) return true;
                if ("prev".equalsIgnoreCase(rel.group(1))) previous = true;
            }
        }
        return !previous && fallback;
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
                    GithubBody.secondaryLimit(response)))) {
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
