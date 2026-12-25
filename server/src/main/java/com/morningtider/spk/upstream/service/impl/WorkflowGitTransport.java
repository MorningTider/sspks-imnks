package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 在临时裸仓库中操作指定的单个流水线文件。只创建父提交的直接后继，
 * 不检出源码、不运行仓库提供的工具，也不读取系统或用户 Git 配置。
 */
@Component
public class WorkflowGitTransport {

    private static final Pattern PATH = Pattern.compile("\\.sspks/[a-zA-Z0-9_][a-zA-Z0-9_.-]*\\.(?:json|ya?ml)");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final int MAX_BYTES = 256 * 1024;

    @Resource
    private HttpsGitVersionLookup git;

    /**
     * 文件不存在时保留确切的分支头，允许首次创建。
     */
    public record Head(String commit, byte[] file) {}

    /**
     * 读取现有分支头以及可选的普通文件。
     *
     * @param repository 项目保存的 HTTPS 地址
     * @param branch 现有分支的短名称
     * @param path 可写目录中的文件
     * @param access 同主机凭证，公开读取时可为空
     * @return 已解析的提交及原始文件
     */
    public Head head(String repository,
        String branch,
        String path,
        GitRepositoryAccessDto access) {
        return withBranch(repository,
            branch,
            path,
            access,
            (directory, parent) ->
                new Head(parent, read(directory, parent, path, access)));
    }

    /**
     * 仅当分支仍指向预览时的提交，才能向已有分支推送一份服务端导出。
     *
     * @param repository 已保存的项目地址
     * @param branch 已核对的分支短名
     * @param path 相对路径
     * @param access 同主机项目 Git 凭证
     * @param expected 原提交
     * @param content 服务端导出的可移植文档
     * @param check 提交发送前复核项目与授权
     * @return 新提交
     */
    public String push(String repository,
        String branch,
        String path,
        GitRepositoryAccessDto access,
        String expected,
        byte[] content,
        Runnable check) {
        if (access == null ||
            expected == null ||
            !SHA.matcher(expected).matches() ||
            content.length == 0 ||
            content.length > MAX_BYTES) throw invalid();
        return withBranch(repository,
            branch,
            path,
            access,
            (directory, parent) -> {
                if (!parent.equals(expected)) throw stale();
                checkEntries(directory, parent, path);
                Path document = Files.write(directory.resolve("workflow-export"),
                    content);
                git.requireSuccess(git.runGit(directory, null, "read-tree", parent));
                String blob = object(directory,
                    "hash-object",
                    "--no-filters",
                    "-w",
                    "--",
                    document.toString());
                git.requireSuccess(git.runGit(directory,
                        null,
                        "update-index",
                        "--add",
                        "--cacheinfo",
                        "100644," + blob + "," + path));
                String tree = object(directory, "write-tree", "--missing-ok");
                String commit = object(directory,
                    "-c",
                    "user.name=SSPKS",
                    "-c",
                    "user.email=sspks@localhost.invalid",
                    "commit-tree",
                    tree,
                    "-p",
                    parent,
                    "-m",
                    "Update " + path);
                String delta = capture(directory,
                    null,
                    "diff-tree",
                    "-r",
                    "--no-commit-id",
                    "--no-renames",
                    "--name-only",
                    "-z",
                    parent,
                    commit);
                if (!delta.equals(path + "\0")) throw stale();
                String ref = "refs/heads/" + branch;
                installGuard(directory, ref, expected, commit);
                check.run();
                if (git.runGit(directory,
                        access,
                        "push",
                        "--quiet",
                        "--no-follow-tags",
                        "--recurse-submodules=no",
                        "--",
                        "analysis",
                        commit + ":" + ref) != 0) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_PUSH);
                }
                return commit;
            });
    }

    // 普通快进也可能错误地重新创建已删除的分支。按 Git 实际收到的远端引用做最后一次核对。
    private void installGuard(Path directory,
        String ref,
        String expected,
        String commit) throws IOException {
        Path hook = Files.createDirectory(directory.resolve("hooks")).resolve("pre-push");
        Files.writeString(hook,
            """
            #!/bin/sh
            read -r local_ref local_sha remote_ref remote_sha || exit 1
            [ "$local_sha" = '%s' ] && [ "$remote_ref" = '%s' ] && [ "$remote_sha" = '%s' ] || exit 1
            if read -r extra; then exit 1; fi
            exit 0
            """.formatted(commit, ref, expected));
        if (!hook.toFile().setExecutable(true, true) ||
            !Files.isExecutable(hook)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_PUSH);
        }
    }

    private byte[] read(Path directory,
        String parent,
        String path,
        GitRepositoryAccessDto access) throws IOException, InterruptedException {
        if (!checkEntries(directory, parent, path)) return null;
        String blob = parent + ":" + path;
        String size = capture(directory,
            access,
            "cat-file",
            "-s",
            blob).strip();
        if (!size.matches("[1-9][0-9]{0,5}") ||
            Integer.parseInt(size) > MAX_BYTES) throw invalid();
        Path output = directory.resolve("document");
        git.requireSuccess(git.runGit(directory, access, output, "cat-file", "blob", blob));
        return Files.readAllBytes(output);
    }

    private boolean checkEntries(Path directory, String parent, String path)
        throws IOException, InterruptedException
    {
        String folder = capture(directory,
            null,
            "ls-tree",
            "-z",
            parent,
            "--",
            ".sspks");
        if (folder.isEmpty()) return false;
        if (!folder.startsWith("040000 tree ")) throw invalid();
        String file = capture(directory,
            null,
            "ls-tree",
            "-z",
            parent,
            "--",
            path);
        if (file.isEmpty()) return false;
        if (!file.startsWith("100644 blob ")) throw invalid();
        return true;
    }

    private String object(Path directory, String... arguments)
        throws IOException, InterruptedException
    {
        String value = capture(directory, null, arguments).strip();
        if (!SHA.matcher(value).matches()) throw invalid();
        return value;
    }

    private String capture(Path directory,
        GitRepositoryAccessDto access,
        String... arguments) throws IOException, InterruptedException {
        Path output = directory.resolve("git-result");
        git.requireSuccess(git.runGit(directory, access, output, arguments));
        return Files.readString(output);
    }

    private interface Operation<T> {
        T run(Path directory, String parent)
            throws IOException, InterruptedException;
    }

    private <T> T withBranch(String repository,
        String branch,
        String path,
        GitRepositoryAccessDto access,
        Operation<T> action) {
        if (branch == null ||
            "HEAD".equals(branch) ||
            branch.startsWith("refs/") ||
            path == null ||
            path.length() > 240 ||
            !PATH.matcher(path).matches()) throw invalid();
        git.validate(repository, "BRANCH", branch);
        try {
            Path directory = Files.createTempDirectory("sspks-workflow-");
            try {
                git.requireSuccess(git.runGit(directory,
                        null,
                        "init",
                        "--bare",
                        "--quiet",
                        "--template="));
                git.requireSuccess(git.runGit(directory,
                        null,
                        "remote",
                        "add",
                        "analysis",
                        repository));
                git.requireSuccess(git.runGit(directory,
                        access,
                        "fetch",
                        "--quiet",
                        "--depth=1",
                        "--filter=blob:none",
                        "--no-tags",
                        "--no-recurse-submodules",
                        "--",
                        "analysis",
                        "refs/heads/" + branch));
                return action.run(directory,
                    object(directory,
                        "rev-parse",
                        "--verify",
                        "FETCH_HEAD^{commit}"));
            } finally {
                git.deleteTemporaryRepository(directory);
            }
        } catch (IOException error) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED,
                error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED,
                error);
        }
    }

    private UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_SCOPE);
    }

    private UpstreamException stale() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_GIT_STALE);
    }
}
