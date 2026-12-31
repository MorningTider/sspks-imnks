package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.exception.UpstreamException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class GitCommitTitleTest {

    @Test
    void readsOnlyTheFirstPhysicalLineOfTheExactObject(@TempDir Path directory) throws Exception {
        HttpsGitVersionLookup git = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(git, "httpsProxy", "");
        ReflectionTestUtils.setField(git, "caFile", "");
        ReflectionTestUtils.setField(git,
            "allowedOrigins",
            "https://git.example");
        assertThrows(UpstreamException.class, () ->
            git.commitTitle("https://git.example/team/app", "main", null));
        assertThrows(UpstreamException.class, () ->
            git.commitTitle("https://other.example/team/app",
                "b".repeat(40),
                null));
        assertEquals(0,
            git.runGit(directory,
                null,
                "init",
                "--bare",
                "--quiet",
                "--template="));
        Path sha = directory.resolve("sha");
        Path msg = directory.resolve("message");
        Files.writeString(msg,
            """
            tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904
            author Fixture <fixture@example.invalid> 1700000000 +0000
            committer Fixture <fixture@example.invalid> 1700000000 +0000

            首行 "title" 🚀
            sensitive second line without a blank separator
            """);
        assertEquals(0,
            git.runGit(directory,
                null,
                sha,
                "hash-object",
                "-t",
                "commit",
                "-w",
                "message"));
        String commit = Files.readString(sha).strip();
        assertEquals("首行 \"title\" 🚀",
            git.readCommitTitle(directory, commit));
        assertThrows(UpstreamException.class, () ->
            git.readCommitTitle(directory, "a".repeat(40)));
    }
}
