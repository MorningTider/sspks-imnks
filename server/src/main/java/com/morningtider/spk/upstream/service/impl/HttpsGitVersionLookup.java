package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import jakarta.annotation.Resource;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 使用 HTTPS Git 协议解析指定的分支或 Tag。
 */
@Service
public class HttpsGitVersionLookup {

    private static final String GIT = "/usr/bin/git";

    static final List<String> CONTAINER_BUILD_FILES = List.of("Dockerfile",
        "Containerfile",
        "docker/Dockerfile",
        "docker/Containerfile");
    static final List<String> COMPOSE_FILES = List.of("compose.yaml",
        "compose.yml",
        "docker-compose.yaml",
        "docker-compose.yml",
        "docker/compose.yaml",
        "docker/compose.yml",
        "docker/docker-compose.yaml",
        "docker/docker-compose.yml");

    private static final List<String> TOOL_FILES = List.of(".tool-versions",
        ".node-version",
        ".nvmrc",
        ".python-version",
        ".java-version",
        ".go-version",
        "rust-toolchain",
        "rust-toolchain.toml",
        "global.json",
        "composer.json",
        "composer.lock",
        "npm-shrinkwrap.json",
        "bun.lock",
        "bun.lockb",
        "pnpm-workspace.yaml",
        "requirements.lock",
        "poetry.lock",
        "gradle/wrapper/gradle-wrapper.properties",
        ".mvn/wrapper/maven-wrapper.properties");

    private static final List<String> MANIFESTS = List.of("compose.yaml",
        "compose.yml",
        "docker-compose.yaml",
        "docker-compose.yml",
        "package.json",
        "Dockerfile",
        "Containerfile",
        "Cargo.toml",
        "go.mod",
        "pom.xml",
        "requirements.lock",
        "requirements.txt",
        "pyproject.toml",
        "build.gradle",
        "build.gradle.kts",
        "CMakeLists.txt");

    private static final List<String> BUILD_FILES = Stream.of(List.of("pom.xml",
            "mvnw",
            "package.json",
            "package-lock.json",
            "pnpm-lock.yaml",
            "yarn.lock",
            "pyproject.toml",
            "setup.py",
            "requirements.txt",
            "go.sum",
            "uv.lock",
            "gradlew",
            "build.gradle",
            "build.gradle.kts",
            "CMakeLists.txt",
            "Cargo.lock",
            "go.mod",
            "Cargo.toml",
            "openapi.json",
            "openapi.yaml",
            "openapi.yml",
            "swagger.json",
            "swagger.yaml",
            "swagger.yml",
            ".spk/build.sh"),
        TOOL_FILES,
        CONTAINER_BUILD_FILES,
        COMPOSE_FILES)
        .flatMap(List::stream)
        .toList();

    private static final List<String> TEMPLATE_FILES = List.of("pom.xml",
        "uv.lock",
        "go.sum",
        "Cargo.lock",
        "package.json",
        "package-lock.json",
        "pnpm-lock.yaml",
        "yarn.lock",
        "pyproject.toml",
        "setup.py",
        "requirements.txt",
        "Dockerfile",
        "Containerfile",
        "compose.yaml",
        "compose.yml",
        "docker-compose.yaml",
        "docker-compose.yml",
        "build.gradle",
        "build.gradle.kts",
        "go.mod",
        "Cargo.toml",
        "CMakeLists.txt");
    private static final Pattern BUILD_PATH = Pattern.compile("(?:[A-Za-z0-9_.@+ -]+/)+[A-Za-z0-9_.-]+");
    private static final int MAX_TREE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DYNAMIC_MANIFESTS = 24;

    @Value("${SPK_GIT_ALLOWED_ORIGINS:https://github.com}")
    private String allowedOrigins;

    @Value("${SPK_GIT_CA_FILE:}")
    private String caFile;

    @Value("${SPK_GIT_HTTPS_PROXY:}")
    private String httpsProxy;

    @Resource
    private NetworkRoutes networkRoutes;

    private String selectedProxy() {
        return networkRoutes == null
            ? httpsProxy
            : networkRoutes.git(httpsProxy);
    }

    @Resource
    private GithubUpstreamVersionService github;

    @Resource
    private GitForgeCatalog catalog;

    /**
     * 校验 Git 仓库地址和版本来源。
     *
     * @param repository 仓库地址
     * @param source 版本来源
     * @param ref 分支或 Tag 名称
     */
    public void validate(String repository, String source, String ref) {
        URI uri;
        try {
            uri = URI.create(repository);
        } catch (IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_INVALID);
        }
        if (!"https".equals(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getRawUserInfo() != null ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null ||
            !uri
                .getRawPath()
                .matches("/[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*/?") ||
            uri.getRawPath().replaceFirst("/$", "").endsWith("/.git") ||
            Arrays.asList(uri.getRawPath().split("/")).contains("..") ||
            !uri.normalize().equals(uri) ||
            uri.getPort() == 0 ||
            uri.getPort() > 65535 ||
            !("BRANCH".equals(source) ||
                "TAG".equals(source) ||
                "RELEASE".equals(source)) ||
            !ref.matches("[a-zA-Z0-9_][a-zA-Z0-9_./+-]{0,254}") ||
            ref.contains("..") ||
            ref.contains("//") ||
            ref.endsWith("/") ||
            Arrays.stream(ref.split("/")).anyMatch(part ->
                    part.startsWith(".") ||
                    part.endsWith(".lock") ||
                    part.endsWith("."))) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_INVALID);
        }
        String origin = "https://" + uri.getHost().toLowerCase(Locale.ROOT);
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            origin += ":" + uri.getPort();
        }
        if (!Arrays.stream(allowedOrigins.split(","))
                .map(String::strip)
                .toList()
                .contains(origin)) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_ORIGIN_DENIED);
        }
        if (uri.getRawPath().matches("/[^/]+/?") &&
            !"GIT".equals(catalog.resolve(origin).provider())) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_INVALID);
        }
    }

    /** 在完整且有上限的标签集中选择最高稳定版本，再解引用到提交。 */
    UpstreamCandidateDto latestTag(String repository,
        String prefix,
        GitRepositoryAccessDto access) {
        validate(repository, "TAG", "version");
        ProcessBuilder command = new ProcessBuilder(GIT,
            "-c",
            "http.followRedirects=false",
            "ls-remote",
            "--tags",
            "--refs",
            "--",
            repository);
        command.directory(new File("/"));
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        configure(command, access);
        String name;
        try {
            Process process = command.start();
            try {
                int limit = 2 * 1024 * 1024;
                FutureTask<byte[]> reader = new FutureTask<>(() ->
                    process.getInputStream().readNBytes(limit + 1));
                Thread.startVirtualThread(reader);
                byte[] bytes = reader.get(15, TimeUnit.SECONDS);
                if (bytes.length > limit) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_TAG_SCAN_LIMIT);
                if (!process.waitFor(1, TimeUnit.SECONDS)) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
                requireSuccess(process.exitValue());
                name = bestTag(new String(bytes, StandardCharsets.UTF_8),
                    prefix);
            } finally {
                if (process.isAlive()) {
                    process
                        .descendants()
                        .forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                }
            }
        } catch (IOException
            | ExecutionException
            | TimeoutException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
        if (name == null) return new UpstreamCandidateDto("TAG", null, null);
        UpstreamCandidateDto result = lookup(repository, "TAG", name, access);
        if (result.commitSha() == null) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        return result;
    }

    static String bestTag(String rows, String prefix) {
        return rows
            .lines()
            .map(row -> row.split("\trefs/tags/", 2))
            .filter(pair -> pair.length == 2 && pair[0].matches("[a-f0-9]{40}"))
            .map(pair -> GitVersions.versionTag(pair[1], prefix))
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .map(GitVersions.VersionTag::name)
            .orElse(null);
    }

    /**
     * 从仓库读取精确引用，注解 Tag 优先使用解引用后的提交。
     *
     * @param repository 仓库地址
     * @param source 版本来源
     * @param ref 分支或 Tag 名称
     * @param access 仓库认证信息
     * @return 版本候选
     */
    public UpstreamCandidateDto lookup(String repository,
        String source,
        String ref,
        GitRepositoryAccessDto access) {
        validate(repository, source, ref);
        String fullRef =
            ("BRANCH".equals(source) ? "refs/heads/" : "refs/tags/") + ref;
        String output = remoteReferences(repository,
            access,
            fullRef,
            fullRef + "^{}");
        if (output.isEmpty()) return new UpstreamCandidateDto(source,
            null,
            null);
        String sha = readRef(output, fullRef + "^{}");
        if (sha == null) sha = readRef(output, fullRef);
        if (sha == null) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        return new UpstreamCandidateDto(source, ref, sha);
    }

    /** 从同一份远端 HEAD 响应取得真实分支和提交，不跟随未来的默认分支变动。 */
    UpstreamCandidateDto defaultBranch(String repository,
        GitRepositoryAccessDto access) {
        validate(repository, "BRANCH", "HEAD");
        return parseHead(repository,
            remoteReferences(repository, access, "HEAD"));
    }

    UpstreamCandidateDto parseHead(String repository, String output) {
        String prefix = "ref: refs/heads/";
        String suffix = "\tHEAD";
        String branch = output
            .lines()
            .filter(line -> line.startsWith(prefix) && line.endsWith(suffix))
            .map(line ->
                line.substring(prefix.length(), line.length() - suffix.length()))
            .findFirst()
            .orElse(null);
        if (branch == null) return new UpstreamCandidateDto("BRANCH",
            null,
            null);
        validate(repository, "BRANCH", branch);
        String sha = readRef(output, "HEAD");
        if (sha == null) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        return new UpstreamCandidateDto("BRANCH", branch, sha);
    }

    private String remoteReferences(String repository,
        GitRepositoryAccessDto access,
        String... refs) {
        ProcessBuilder command = new ProcessBuilder(GIT,
            "-c",
            "http.followRedirects=false",
            "ls-remote",
            "--symref",
            "--exit-code",
            "--",
            repository);
        command.command().addAll(List.of(refs));
        command.directory(new File("/"));
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        configure(command, access);
        Process process = null;
        try {
            process = command.start();
            if (!process.waitFor(12, TimeUnit.SECONDS)) {
                throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
            }
            if (process.exitValue() == 2) return "";
            if (process.exitValue() != 0) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
            return new String(process.getInputStream().readNBytes(4096),
                StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    /**
     * 从已授权的 HTTPS 仓库获取完整分支历史，以验证提交祖先关系。
     *
     * @param repository 仓库地址
     * @param ref 分支名称
     * @param previous 上次观察到的提交
     * @param current 当前观察到的提交
     * @param access 仓库认证信息
     * @return 当前提交是否包含上次观察到的提交
     */
    public boolean isFastForward(String repository,
        String ref,
        String previous,
        String current,
        GitRepositoryAccessDto access) {
        validate(repository, "BRANCH", ref);
        if (!previous.matches("[a-f0-9]{40}") ||
            !current.matches("[a-f0-9]{40}")) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
        try {
            Path directory = Files.createTempDirectory("sspks-git-history-");
            try {
                requireSuccess(runGit(directory,
                        null,
                        "init",
                        "--bare",
                        "--quiet",
                        "--template="));
                requireSuccess(runGit(directory,
                        access,
                        "fetch",
                        "--quiet",
                        "--no-tags",
                        "--no-recurse-submodules",
                        "--",
                        repository,
                        "refs/heads/" + ref));
                requireSuccess(runGit(directory,
                        null,
                        "merge-base",
                        "--is-ancestor",
                        current,
                        "FETCH_HEAD"));
                requireSuccess(runGit(directory,
                        null,
                        "merge-base",
                        "--is-ancestor",
                        "FETCH_HEAD",
                        current));
                if (runGit(directory,
                        null,
                        "cat-file",
                        "-e",
                        previous + "^{commit}") == 128) {
                    return false;
                }
                int result = runGit(directory,
                    null,
                    "merge-base",
                    "--is-ancestor",
                    previous,
                    current);
                if (result == 1) {
                    return false;
                }
                requireSuccess(result);
                return true;
            } finally {
                deleteTemporaryRepository(directory);
            }
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
    }

    /**
     * 检查固定提交中已知的构建入口，不检出或执行源码。
     *
     * @param repository 已保存的仓库地址
     * @param commit 已检测的提交 SHA
     * @param access 仓库认证信息，可为空
     * @return 提交中的构建入口路径
     */
    public BuildFiles buildFiles(String repository,
        String commit,
        GitRepositoryAccessDto access) {
        validate(repository, "BRANCH", "analysis");
        if (!commit.matches("[a-f0-9]{40}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        try {
            Path directory = Files.createTempDirectory("sspks-git-analysis-");
            try {
                fetchFixedCommit(directory, repository, commit, access);
                return inspectCommit(directory, commit, access);
            } finally {
                deleteTemporaryRepository(directory);
            }
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
    }

    BuildFiles inspectCommit(Path directory,
        String commit,
        GitRepositoryAccessDto access) throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>(List.of("ls-tree", "--full-tree", "-z", commit, "--"));
        arguments.addAll(BUILD_FILES);
        Path output = directory.resolve("build-files");
        requireSuccess(runGit(directory, null, output, arguments.toArray(String[]::new)));
        List<String> names = Arrays.stream(Files.readString(output).split("\\x00"))
            .filter(entry ->
                    entry.startsWith("100644 blob ") ||
                    entry.startsWith("100755 blob "))
            .map(entry -> entry.substring(entry.indexOf('\t') + 1))
            .filter(BUILD_FILES::contains)
            .toList();
        Map<String, String> manifests = new HashMap<>();
        NestedBuildFiles nested = readNestedBuildFiles(directory, commit);
        List<String> roots = new ArrayList<>(names);
        List<String> projects = nested
            .names()
            .stream()
            .filter(name -> !name.contains("/"))
            .toList();
        roots.addAll(projects.stream().limit(MAX_DYNAMIC_MANIFESTS).toList());
        List<String> children = nested
            .names()
            .stream()
            .filter(name -> name.contains("/"))
            .toList();
        List<String> requested = children
            .stream()
            .filter(name -> !roots.contains(name))
            .filter(HttpsGitVersionLookup::manifest)
            .toList();
        boolean incomplete =
            nested.truncated() ||
            projects.size() > MAX_DYNAMIC_MANIFESTS ||
            requested.size() > MAX_DYNAMIC_MANIFESTS;
        // 只读同一提交中的普通文件。动态发现的根目录项目和子目录清单分别限量。
        for (String path : Stream.concat(roots.stream().filter(HttpsGitVersionLookup::manifest),
            requested.stream().limit(MAX_DYNAMIC_MANIFESTS)).toList()) {
            String contents = readManifest(directory,
                commit,
                path,
                output,
                access);
            if (contents != null) manifests.put(path, contents);
            else incomplete = true;
        }
        // go.mod 也用于库。每个模块最多读一个普通 main.go，拒绝猜测多个 cmd 程序。
        for (String module : manifests
            .keySet()
            .stream()
            .filter(name -> name.equals("go.mod") || name.endsWith("/go.mod"))
            .toList()) {
            String main = NativeSourcePlans.goSource(module.substring(0, module.lastIndexOf('/') + 1),
                nested.regularPaths());
            if (main != null) {
                String source = readManifest(directory,
                    commit,
                    main,
                    output,
                    access);
                if (source != null) manifests.put(main, source);
            }
        }
        return new BuildFiles(List.copyOf(roots),
            Map.copyOf(manifests),
            children,
            incomplete,
            nested.regularPaths(),
            nested.gitlinkCount());
    }

    private NestedBuildFiles readNestedBuildFiles(Path directory, String commit)
        throws IOException, InterruptedException
    {
        ProcessBuilder command = new ProcessBuilder(GIT,
            "ls-tree",
            "-r",
            "-z",
            "--full-tree",
            commit);
        command.directory(directory.toFile());
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        configure(command, null);
        Process process = command.start();
        FutureTask<byte[]> read = new FutureTask<>(() ->
            process.getInputStream().readNBytes(MAX_TREE_BYTES + 1));
        Thread.startVirtualThread(read);
        try {
            byte[] bytes = read.get(25, TimeUnit.SECONDS);
            boolean truncated = bytes.length > MAX_TREE_BYTES;
            if (!truncated) {
                if (!process.waitFor(1, TimeUnit.SECONDS)) {
                    throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
                }
                requireSuccess(process.exitValue());
            }
            String listing = new String(bytes,
                0,
                Math.min(bytes.length, MAX_TREE_BYTES),
                StandardCharsets.UTF_8);
            // 仅统计读取上限内的完整 gitlink。子模块不参与文件匹配，不读取路径、地址或目标提交。
            List<String> names = new ArrayList<>();
            int gitlinkCount = 0;
            for (String entry : listing
                .substring(0, listing.lastIndexOf('\0') + 1)
                .split("\\x00")) {
                if (entry.startsWith("160000 commit ")) gitlinkCount++;
                else if (entry.startsWith("100644 blob ") ||
                    entry.startsWith("100755 blob ")) {
                    names.add(entry.substring(entry.indexOf('\t') + 1));
                }
            }
            return new NestedBuildFiles(names.stream().filter(this::nestedTemplateFile).toList(),
                truncated,
                Set.copyOf(names),
                gitlinkCount);
        } catch (ExecutionException | TimeoutException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } finally {
            process.destroyForcibly();
        }
    }

    private static boolean toolFile(String path) {
        return TOOL_FILES.stream().anyMatch(file -> path.equals(file) || path.endsWith("/" + file));
    }

    private static boolean manifest(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        return (MANIFESTS.contains(file) ||
            file.endsWith(".csproj") ||
            (toolFile(path) &&
                !file.endsWith(".lock") &&
                !file.equals("bun.lockb") &&
                !file.equals("pnpm-workspace.yaml") &&
                !file.equals("npm-shrinkwrap.json")));
    }

    private boolean nestedTemplateFile(String name) {
        int separator = name.lastIndexOf('/');
        if (name.length() > 512) return false;
        if (separator < 0) return name.matches("[A-Za-z0-9_.-]+\\.csproj");
        String file = name.substring(separator + 1);
        return (BUILD_PATH.matcher(name).matches() &&
            (TEMPLATE_FILES.contains(file) ||
                toolFile(name) ||
                file.endsWith(".csproj")));
    }

    /**
     * 从固定 Git 提交读取普通文件，不检出或执行项目源码。
     *
     * @param repository 仓库地址
     * @param commit 完整的提交 SHA
     * @param name 源码内的相对路径
     * @param access 可选的 Git 凭证
     * @return 文件原始字节
     */
    public byte[] sourceFile(String repository,
        String commit,
        String name,
        GitRepositoryAccessDto access) {
        validateFile(repository, commit, name);
        if (access == null && selectedProxy().isBlank() && caFile.isBlank()) {
            Optional<byte[]> bytes = github.trySourceFile(repository,
                commit,
                name);
            if (bytes.isPresent()) {
                return bytes.get();
            }
        }
        return fetchFile(repository, commit, name, access, 4 * 1024 * 1024);
    }

    /**
     * 从项目绑定的 HTTPS Git 仓库读取固定提交内的流水线文件。
     * 不借用平台 GitHub API 凭证，不检出工作树，不运行仓库脚本。
     *
     * @param repository 已保存的仓库地址
     * @param commit 完整提交标识
     * @param name 仓库中的文件路径
     * @param access 项目仓库主机对应的凭证，无凭证时匿名读取
     * @param maxBytes 文件字节上限
     * @return 普通文件的原始字节
     */
    public byte[] workflowFile(String repository,
        String commit,
        String name,
        GitRepositoryAccessDto access,
        int maxBytes) {
        validateFile(repository, commit, name);
        if (!Files.isExecutable(Path.of(GIT))) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_MISSING);
        return fetchFile(repository,
            commit,
            name,
            access,
            Math.min(maxBytes, 4 * 1024 * 1024));
    }

    private void validateFile(String repository, String commit, String name) {
        validate(repository, "BRANCH", "source-file");
        if (commit == null ||
            !commit.matches("[a-f0-9]{40}") ||
            name == null ||
            name.length() > 512 ||
            !name.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*") ||
            Arrays.stream(name.split("/")).anyMatch(part -> ".".equals(part) || "..".equals(part))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
        }
    }

    private byte[] fetchFile(String repository,
        String commit,
        String name,
        GitRepositoryAccessDto access,
        int maxBytes) {
        try {
            Path directory = Files.createTempDirectory("sspks-git-source-");
            try {
                return readSourceFile(directory,
                    repository,
                    commit,
                    name,
                    access,
                    maxBytes);
            } finally {
                deleteTemporaryRepository(directory);
            }
        } catch (IOException error) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE,
                error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE,
                error);
        }
    }

    private byte[] readSourceFile(Path directory,
        String repository,
        String commit,
        String name,
        GitRepositoryAccessDto access,
        int maxBytes) throws IOException, InterruptedException {
        fetchFixedCommit(directory, repository, commit, access);
        Path output = directory.resolve("source-file");
        requireSuccess(runGit(directory,
                null,
                output,
                "rev-parse",
                "--verify",
                "FETCH_HEAD^{commit}"));
        if (!commit.equals(Files.readString(output).strip())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
        }
        requireSuccess(runGit(directory,
                null,
                output,
                "ls-tree",
                "--full-tree",
                "-z",
                commit,
                "--",
                name));
        String entry = Files.readString(output);
        if (!entry.startsWith("100644 blob ") &&
            !entry.startsWith("100755 blob ")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
        }
        String blob = commit + ":" + name;
        requireSuccess(runGit(directory, access, output, "cat-file", "-s", blob));
        String size = Files.readString(output).strip();
        if (!size.matches("[0-9]{1,7}") || Integer.parseInt(size) > maxBytes) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE);
        }
        requireSuccess(runGit(directory, access, output, "cat-file", "blob", blob));
        return Files.readAllBytes(output);
    }

    /**
     * 从固定提交中提取标题，不解析分支头，不检出源码。
     *
     * @param repository 已保存的 HTTPS 仓库地址
     * @param commit 本次运行锁定的完整提交 SHA
     * @param access 本次仓库的 Git 认证信息，匿名读取时为空
     * @return 提交信息首行，空行不会被后续正文替代
     */
    public String commitTitle(String repository,
        String commit,
        GitRepositoryAccessDto access) {
        validate(repository, "BRANCH", commit);
        if (!commit.matches("[a-f0-9]{40}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        try {
            Path directory = Files.createTempDirectory("sspks-git-title-");
            try {
                fetchFixedCommit(directory,
                    repository,
                    commit,
                    access,
                    "--filter=tree:0");
                return readCommitTitle(directory, commit);
            } finally {
                deleteTemporaryRepository(directory);
            }
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
    }

    String readCommitTitle(Path directory, String commit)
        throws IOException, InterruptedException
    {
        Path output = Files.createTempFile(directory, "git-message-", ".txt");
        try {
            // %s 会把没有空行分隔的多行内容拼成一行。保留原始换行，只使用第一行。
            requireSuccess(runGit(directory,
                    null,
                    output,
                    "log",
                    "--no-walk",
                    "-1",
                    "--no-notes",
                    "--no-show-signature",
                    "--encoding=UTF-8",
                    "--format=%H%n%B",
                    commit,
                    "--"));
            try (var stream = Files.newInputStream(output)) {
                String[] lines = new String(stream.readNBytes(8192),
                    StandardCharsets.UTF_8).split("\\R", 3);
                if (lines.length < 2 || !commit.equals(lines[0])) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
                }
                return lines[1];
            }
        } finally {
            Files.deleteIfExists(output);
        }
    }

    private void fetchFixedCommit(Path directory,
        String repository,
        String commit,
        GitRepositoryAccessDto access) throws IOException, InterruptedException {
        fetchFixedCommit(directory,
            repository,
            commit,
            access,
            "--filter=blob:none");
    }

    private void fetchFixedCommit(Path directory,
        String repository,
        String commit,
        GitRepositoryAccessDto access,
        String filter) throws IOException, InterruptedException {
        requireSuccess(runGit(directory, null, "init", "--bare", "--quiet", "--template="));
        requireSuccess(runGit(directory, null, "remote", "add", "analysis", repository));
        requireSuccess(runGit(directory,
                access,
                "fetch",
                "--quiet",
                "--depth=1",
                filter,
                "--no-tags",
                "--no-recurse-submodules",
                "--",
                "analysis",
                commit));
        requireSuccess(runGit(directory,
                null,
                "merge-base",
                "--is-ancestor",
                commit,
                "FETCH_HEAD"));
    }

    private String readManifest(Path directory,
        String commit,
        String name,
        Path output,
        GitRepositoryAccessDto access) throws IOException, InterruptedException {
        String blob = commit + ":" + name;
        if (runGit(directory, access, output, "cat-file", "-s", blob) != 0) {
            return null;
        }
        String size = Files.readString(output).strip();
        if (!size.matches("[0-9]{1,5}") || Integer.parseInt(size) > 65536) {
            return null;
        }
        return runGit(directory, access, output, "cat-file", "blob", blob) == 0
            ? new String(Files.readAllBytes(output), StandardCharsets.UTF_8)
            : null;
    }

    /**
     * 仓库分析所需的构建文件、已读清单与普通文件路径。完整路径仅作内存匹配，子模块仅记录数量。
     */
    public record BuildFiles(List<String> names,
        Map<String, String> manifests,
        List<String> nestedNames,
        boolean nestedScanTruncated,
        Set<String> regularPaths,
        int gitlinkCount) {
        public BuildFiles(List<String> names,
            Map<String, String> manifests,
            List<String> nestedNames,
            boolean nestedScanTruncated,
            Set<String> regularPaths) {
            this(names,
                manifests,
                nestedNames,
                nestedScanTruncated,
                regularPaths,
                0);
        }

        public BuildFiles(List<String> names,
            Map<String, String> manifests,
            List<String> nestedNames,
            boolean nestedScanTruncated) {
            this(names, manifests, nestedNames, nestedScanTruncated, Set.of());
        }
    }

    private record NestedBuildFiles(List<String> names,
        boolean truncated,
        Set<String> regularPaths,
        int gitlinkCount) {}

    void deleteTemporaryRepository(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    int runGit(Path directory,
        GitRepositoryAccessDto access,
        String... arguments) throws IOException, InterruptedException {
        return runGit(directory, access, null, arguments);
    }

    int runGit(Path directory,
        GitRepositoryAccessDto access,
        Path output,
        String... arguments) throws IOException, InterruptedException {
        ProcessBuilder command = new ProcessBuilder(GIT,
            "-c",
            "http.followRedirects=false");
        command.command().addAll(List.of(arguments));
        command.directory(directory.toFile());
        command.redirectOutput(output == null
                ? ProcessBuilder.Redirect.DISCARD
                : ProcessBuilder.Redirect.to(output.toFile()));
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        configure(command, access);
        Process process = command.start();
        try {
            if (!process.waitFor(25, TimeUnit.SECONDS)) {
                throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
            }
            return process.exitValue();
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    void requireSuccess(int exitCode) {
        if (exitCode != 0) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED);
        }
    }

    private void configure(ProcessBuilder command,
        GitRepositoryAccessDto access) {
        command.command().addAll(1, List.of("-c", "http.version=HTTP/1.1"));
        Map<String, String> environment = command.environment();
        environment.clear();
        environment.put("PATH", "/usr/bin:/bin");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_TERMINAL_PROMPT", "0");
        environment.put("GIT_ALLOW_PROTOCOL", "https");
        String selected = selectedProxy();
        if (!selected.isBlank()) {
            environment.put("https_proxy", selected);
        }
        if (!caFile.isBlank()) {
            environment.put("GIT_SSL_CAINFO", caFile);
        }
        if (access != null) {
            String credentials = access.username() + ":" + access.secret();
            environment.put("GIT_CONFIG_COUNT", "1");
            environment.put("GIT_CONFIG_KEY_0", "http.extraHeader");
            environment.put("GIT_CONFIG_VALUE_0",
                "Authorization: Basic " +
                    Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private String readRef(String output, String ref) {
        return output
            .lines()
            .map(line -> line.split("\t", 2))
            .filter(parts ->
                    parts.length == 2 &&
                    ref.equals(parts[1]) &&
                    parts[0].matches("[a-f0-9]{40}"))
            .map(parts -> parts[0])
            .findFirst()
            .orElse(null);
    }
}
