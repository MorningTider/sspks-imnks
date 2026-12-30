package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.ResourceReleaseCache.Key;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

/** 用本地生成的套件验证发行跟踪，只替代上游查询和网络传输。 */
class ResourceReleaseProbeTest {

    private static final String REPOSITORY =
        "https://github.com/example/readers";
    private static final String RULE = "_amd64.spk";
    private static final String PREFIX = "nas-";
    private static final String NAME = "reader_amd64.spk";
    private static final String COMMIT = "a".repeat(40);
    private final UpstreamVersionService versions = mock(UpstreamVersionService.class);
    private final ForgeReleases forges = mock(ForgeReleases.class);
    private final UpstreamAssetImportService imports = spy(new UpstreamAssetImportServiceImpl());
    private final ResourceReleaseProbe probe = new ResourceReleaseProbe();
    private final ObjectMapper json = new ObjectMapper();
    private final WorkflowResources workflow = new WorkflowResources();

    @TempDir
    Path storage;

    private Path temporary;
    private byte[] content;

    private ResourceReleaseCache cache() {
        ResourceReleaseCache cache = new ResourceReleaseCache();
        ReflectionTestUtils.setField(cache, "mapper", json);
        ReflectionTestUtils.setField(cache, "storage", storage.toString());
        ReflectionTestUtils.setField(cache, "imports", imports);
        return cache;
    }

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(probe, "versions", versions);
        ReflectionTestUtils.setField(probe, "forges", forges);
        ReflectionTestUtils.setField(probe, "imports", imports);
        ReflectionTestUtils.setField(probe, "cache", cache());
        ReflectionTestUtils.setField(workflow, "releaseCache", cache());
        ReflectionTestUtils.setField(workflow, "imports", imports);
        ReflectionTestUtils.setField(workflow, "versions", versions);
        doAnswer(invocation -> {
            temporary = invocation.getArgument(1);
            Files.write(temporary, content);
            return null;
        })
            .when(imports)
            .download(any(), any());
    }

    @Test
    void pinsExactlyOneGithubAssetAndChecksActualPayload() throws Exception {
        content = archive("reader", "2.10.0-23", "no");
        UpstreamAssetDto match = asset(NAME);
        github("nas-v2.10.0", match, asset("reader_arm.spk"));
        Location pinned = probe.resolve(REPOSITORY, RULE, PREFIX, previous());
        assertEquals(REPOSITORY, pinned.repository());
        assertEquals("nas-v2.10.0", pinned.tag());
        assertEquals(PREFIX, pinned.tagPrefix());
        assertEquals(RULE, pinned.suffix());
        assertEquals(Boolean.TRUE, pinned.trackLatest());
        assertEquals(match.digest().substring(7), pinned.sha256());
        assertEquals("reader", pinned.packageId());
        assertEquals("2.10.0-23", pinned.packageVersion());
        assertFalse(Files.exists(temporary));
        verifyNoInteractions(forges);
    }

    @Test
    void usesAuthorizedForgeAndExpandsVersionRule() throws Exception {
        String repository = "https://forge.example/studio/paint";
        content = archive("paint", "3.4.5-2", "no");
        when(forges.validate(repository, "RELEASE", "", "", true, false)).thenReturn(GitForge.FORGEJO);
        when(forges.preview(GitForge.FORGEJO,
                repository,
                "RELEASE",
                "",
                "",
                false,
                null)).thenReturn(new UpstreamCandidateDto("RELEASE",
                "v3.4.5",
                COMMIT,
                List.of(asset("paint_3.4.5.spk"), asset("test-paint_3.4.5.spk"))));
        Location pinned = probe.resolve(repository,
            "paint_{version}.spk",
            null,
            null);
        assertEquals("paint", pinned.packageId());
        assertEquals("v3.4.5", pinned.tag());
        assertEquals("", pinned.tagPrefix());
        assertFalse(Files.exists(temporary));
        verifyNoInteractions(versions);
    }

    @Test
    void neverRedownloadsUnchangedOrMovedTagsOrOlderVersions() throws Exception {
        content = archive("reader", "2.9.0-11", "no");
        UpstreamAssetDto same = asset(NAME);
        github(previous().tag(), same);
        Location previous = probe.resolve(REPOSITORY, RULE, PREFIX, null);
        clearInvocations(imports);
        assertSame(previous, probe.resolve(REPOSITORY, RULE, PREFIX, previous));
        github(previous.tag(),
            new UpstreamAssetDto(NAME,
                32,
                "sha256:" + "c".repeat(64),
                "https://example.org/demo"));
        rejects(UpstreamErrorCode.RESOURCE_TAG_REPLACED);
        for (String tag : List.of("nas-v2.8.9", "nas-v2.9.0+rebuild")) {
            github(tag, same);
            rejects(UpstreamErrorCode.RESOURCE_VERSION_NOT_NEWER);
        }
        github("nas-v2.11.0-rc.1", same);
        rejects(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
        verify(imports, never()).download(any(), any());
    }

    private void useSnapshot(Location pinned, boolean follow) throws Exception {
        Step step = json.readValue("""
            {"kind":"RESOURCE","value":"RELEASE","id":"get","settings":{"resource":{
            "id":"resource","revisionId":"old","sha256":"%s","followLatest":%s}}}
            """.formatted(pinned.sha256(), follow),
            Step.class);
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setProjectId("project");
        run.setId("run");
        Map<String, JsonNode> inputs = Map.of("tag",
            TextNode.valueOf(pinned.tag()),
            "repository",
            TextNode.valueOf(pinned.repository()),
            "suffix",
            TextNode.valueOf(pinned.suffix()));
        workflow.releaseArtifact(run, step, inputs);
    }

    private void expectImport(Location pinned,
        byte[] original) throws Exception {
        doAnswer(invocation -> {
            UpstreamCandidateDto release = invocation.getArgument(2);
            assertEquals(pinned.tag(), release.ref());
            assertEquals(COMMIT, release.commitSha());
            assertArrayEquals(original,
                Files.readAllBytes(invocation.getArgument(4)));
            return mock(SpkArtifactDto.class);
        })
            .when(imports)
            .storeDetectedAsset(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void oldRevisionSurvivesAReleaseChangeAndUpstreamRemoval(boolean follow) throws Exception {
        byte[] original = archive("reader", "18.6-10027", "no");
        content = original;
        UpstreamAssetDto raw = asset(NAME);
        github("nas-v18.6-10027",
            new UpstreamAssetDto(NAME,
                raw.size(),
                raw.digest(),
                raw.downloadUrl() + "?signed=transient"));
        Location pinned = probe.resolve(REPOSITORY, RULE, PREFIX, null);
        content = archive("reader", "18.6-10028", "no");
        github("nas-v18.6-10028", asset(NAME));
        probe.resolve(REPOSITORY, RULE, PREFIX, pinned);
        clearInvocations(imports, versions);
        expectImport(pinned, original);
        useSnapshot(pinned, follow);
        useSnapshot(pinned, follow);
        verifyNoInteractions(versions);
        verify(imports, never()).download(any(), any());
        verify(imports, times(2)).storeDetectedAsset(any(),
            any(),
            any(),
            any(),
            any());
        assertNull(cache().read(new Key(REPOSITORY + "-other",
                    pinned.tag(),
                    RULE,
                    pinned.sha256())));
        assertEquals(raw.downloadUrl(),
            cache()
                .read(new Key(REPOSITORY, pinned.tag(), RULE, pinned.sha256()))
                .asset()
                .downloadUrl());
    }

    @Test
    void corruptPayloadCannotBeImportedAndRefreshRepairsOnlyThePinnedDigest() throws Exception {
        content = archive("reader", "2.10.0-23", "no");
        github("nas-v2.10.0", asset(NAME));
        Location pinned = probe.resolve(REPOSITORY, RULE, PREFIX, null);
        Key key = new Key(REPOSITORY, pinned.tag(), RULE, pinned.sha256());
        Path file = cache().read(key).file();
        Files.write(file, new byte[content.length]);
        assertEquals(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY.getCode(),
            assertThrows(UpstreamException.class, () ->
                useSnapshot(pinned, true)).getErrorCode());
        verify(imports, never()).storeDetectedAsset(any(),
            any(),
            any(),
            any(),
            any());
        assertSame(pinned, probe.resolve(REPOSITORY, RULE, PREFIX, pinned));
        assertArrayEquals(content, Files.readAllBytes(file));
        Files.delete(file);
        assertSame(pinned, probe.resolve(REPOSITORY, RULE, PREFIX, pinned));
        assertArrayEquals(content, Files.readAllBytes(file));
    }

    @Test
    void legacyRunBackfillsOnlyItsOwnTagThenRetriesOffline() throws Exception {
        content = archive("reader", "2.9.0-11", "no");
        UpstreamAssetDto original = asset(NAME);
        Location pinned = new Location(REPOSITORY,
            null,
            previous().tag(),
            RULE,
            null,
            original.digest().substring(7),
            null,
            true,
            PREFIX,
            "reader",
            "2.9.0-11");
        WorkflowSnapshots snapshots = mock(WorkflowSnapshots.class);
        ReflectionTestUtils.setField(workflow, "flowSnapshots", snapshots);
        when(snapshots.project("project")).thenReturn(mock(UpstreamProjectDto.class));
        when(versions.releaseByTag(REPOSITORY, pinned.tag())).thenReturn(new UpstreamCandidateDto("RELEASE",
                pinned.tag(),
                COMMIT,
                List.of(original)));
        expectImport(pinned, content);
        useSnapshot(pinned, true);
        useSnapshot(pinned, true);
        verify(versions).releaseByTag(REPOSITORY, pinned.tag());
        verify(imports).download(any(), any());
        verify(imports, times(2)).storeDetectedAsset(any(),
            any(),
            any(),
            any(),
            any());
    }

    @Test
    void rejectsMissingReleaseAndAmbiguousOrUnverifiedAttachments() throws Exception {
        content = archive("reader", "2.10.0-23", "no");
        github(null);
        rejects(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        github("nas-v2.10.0", asset("reader_arm.spk"));
        rejects(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        github("nas-v2.10.0", asset(NAME), asset("second_" + NAME));
        rejects(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        github("nas-v2.10.0",
            new UpstreamAssetDto(NAME, 32, null, "https://example.org/demo"));
        rejects(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        verifyNoInteractions(imports);
    }

    @Test
    void refusesBadDigestWrongSizeOrInvalidSpkAndCleansUp() throws Exception {
        content = archive("reader", "2.10.0-23", "no");
        github("nas-v2.10.0", asset(NAME));
        content[0] ^= 1;
        rejects(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        assertFalse(Files.exists(temporary));
        content = new byte[32];
        rejects(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        assertFalse(Files.exists(temporary));
        github("nas-v2.10.0", asset(NAME));
        rejects(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
        assertFalse(Files.exists(temporary));
    }

    @Test
    void refusesPackageChangesBetaOrVersionRegressionsDespiteNewerTag() throws Exception {
        content = archive("another", "2.10.0-23", "no");
        github("nas-v2.10.0", asset(NAME));
        rejects(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
        assertFalse(Files.exists(temporary));
        content = archive("reader", "2.10.0-23", "yes");
        github("nas-v2.10.0", asset(NAME));
        rejects(UpstreamErrorCode.RESOURCE_UNSTABLE_SPK);
        for (String version : List.of("2.9.0-9", "2.9.0-11")) {
            content = archive("reader", version, "no");
            github("nas-v2.10.0", asset(NAME));
            rejects(UpstreamErrorCode.RESOURCE_VERSION_NOT_NEWER);
            assertFalse(Files.exists(temporary));
        }
    }

    private Location previous() {
        return new Location(REPOSITORY,
            null,
            "nas-v2.9.0",
            RULE,
            null,
            "b".repeat(64),
            null,
            true,
            PREFIX,
            "reader",
            "2.9.0-11");
    }

    private void rejects(UpstreamErrorCode expected) {
        UpstreamException error = assertThrows(UpstreamException.class, () ->
            probe.resolve(REPOSITORY, RULE, PREFIX, previous()));
        assertEquals(expected.getCode(), error.getErrorCode());
    }

    private void github(String tag, UpstreamAssetDto... assets) {
        when(versions.preview(REPOSITORY, "RELEASE", PREFIX, "")).thenReturn(new UpstreamCandidateDto("RELEASE",
                tag,
                tag == null ? null : COMMIT,
                List.of(assets)));
    }

    private UpstreamAssetDto asset(String name) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        return new UpstreamAssetDto(name,
            content.length,
            "sha256:" + hash,
            "https://example.org/" + name);
    }

    private byte[] archive(String id,
        String version,
        String beta) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        String info =
            "package=\"" +
            id +
            "\"\nversion=\"" +
            version +
            "\"\narch=\"x86_64\"\nbeta=\"" +
            beta +
            "\"\n";
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(file)) {
            write(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            write(tar, "package.tgz", payload.toByteArray());
        }
        return file.toByteArray();
    }

    private void write(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
