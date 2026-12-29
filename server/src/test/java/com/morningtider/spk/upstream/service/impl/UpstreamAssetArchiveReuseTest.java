package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.service.impl.BuildDependencyArchiveServiceImpl;
import com.morningtider.spk.platform.OperationFixtures;
import com.morningtider.spk.upstream.component.GithubAssetDownloader;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class UpstreamAssetArchiveReuseTest {

    @TempDir
    private Path storage;

    private final byte[] payload = "checked upstream attachment".getBytes(StandardCharsets.UTF_8);
    private final UpstreamAssetImportServiceImpl service =
        new UpstreamAssetImportServiceImpl();
    private boolean offline;
    private int downloads;

    @BeforeEach
    void setUp() {
        BuildDependencyMirrorClient mirrors = new BuildDependencyMirrorClient();
        ReflectionTestUtils.setField(mirrors, "allowedOrigins", "");
        ReflectionTestUtils.setField(mirrors, "tokenConfiguration", "");
        ReflectionTestUtils.setField(mirrors, "proxyAddress", "");
        mirrors.configure();
        BuildDependencyArchiveServiceImpl archives =
            new BuildDependencyArchiveServiceImpl();
        ReflectionTestUtils.setField(archives, "directory", storage.toString());
        ReflectionTestUtils.setField(archives,
            "settings",
            OperationFixtures.settings(1024L * 1024));
        ReflectionTestUtils.setField(archives, "mirrors", mirrors);
        ReflectionTestUtils.setField(service, "dependencyArchives", archives);
        ReflectionTestUtils.setField(service,
            "objectMapper",
            new ObjectMapper());
        ReflectionTestUtils.setField(service,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    downloads++;
                    if (offline) {
                        throw new IOException("Upstream unavailable");
                    }
                    Files.write(target, payload);
                }
            });
    }

    @Test
    void reusesAnExactArchiveWhenUpstreamIsUnavailable() throws Exception {
        UpstreamCandidateDto release = release("v1.2.3", "a".repeat(40));
        BuildDependencyArchiveDto saved = prepare(release);
        offline = true;

        assertEquals(saved, prepare(release));
        assertEquals(1, downloads);
    }

    @Test
    void checksReleaseProvenanceEvenWhenAttachmentBytesMatch() throws Exception {
        BuildDependencyArchiveDto saved = prepare(release("v1.2.3", "a".repeat(40)));
        BuildDependencyArchiveDto next = prepare(release("v1.2.3", "b".repeat(40)));

        assertNotEquals(saved.sha256(), next.sha256());
        assertEquals(2, downloads);
    }

    @Test
    void rejectsAnArchiveWhoseStoredBytesNoLongerMatchItsDigest() throws Exception {
        UpstreamCandidateDto release = release("v1.2.3", "a".repeat(40));
        BuildDependencyArchiveDto saved = prepare(release);
        Path path = storage.resolve(saved.sha256() + ".tar.gz");
        byte[] compressed = Files.readAllBytes(path);
        compressed[4] ^= 1;
        Files.write(path, compressed);
        offline = true;

        UpstreamException error = assertThrows(UpstreamException.class, () ->
            prepare(release));
        assertEquals(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE.getCode(),
            error.getErrorCode());
        assertEquals(2, downloads);
    }

    private BuildDependencyArchiveDto prepare(UpstreamCandidateDto release) {
        return service.prepareSnapshotAsset(release,
            release.assets().getFirst().name());
    }

    private UpstreamCandidateDto release(String tag,
        String commit) throws Exception {
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        return new UpstreamCandidateDto("RELEASE",
            tag,
            commit,
            List.of(new UpstreamAssetDto("frontend.zip",
                    payload.length,
                    "sha256:" + digest,
                    "https://github.com/example/frontend/releases/download/" +
                        tag +
                        "/frontend.zip")));
    }
}
