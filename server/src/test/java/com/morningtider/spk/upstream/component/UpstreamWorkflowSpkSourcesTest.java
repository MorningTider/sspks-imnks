package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.service.impl.ExternalSourceConfigServiceImpl;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UpstreamWorkflowSpkSourcesTest {

    @Test
    void choosesOneStaticSpkLinkAndRejectsAmbiguity() throws Exception {
        URI page = URI.create("https://vendor.example/synology/download.html");
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public byte[] fetchPage(URI address) {
                assertEquals(page, address);
                return """
                <a href="./stable_x86.spk">x86</a>
                <a href="./stable_arm.spk">ARM</a>
                <a href="http://another.example/old_x86.spk">HTTP</a>
                <a href="./stable_x86.spk">Mirror link</a>
                """.getBytes(StandardCharsets.UTF_8);
            }
        };
        UpstreamWorkflowSpkSources sources = new UpstreamWorkflowSpkSources();
        ReflectionTestUtils.setField(sources, "client", client);
        assertEquals("https://vendor.example/synology/stable_x86.spk",
            sources.discover(page.toString(), "_x86.spk"));
        assertThrows(UpstreamException.class, () ->
            sources.discover(page.toString(), ".spk"));
        assertThrows(UpstreamException.class, () ->
            sources.discover(page.toString(), "_mips.spk"));
    }

    @Test
    void fillsTheVersionPlaceholderInAWebsiteResource() throws Exception {
        URI page = URI.create("https://vendor.example/synology-server.html");
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public byte[] fetchPage(URI address) {
                return """
                <a href="./synology72_{version}_x86_64.spk">x86</a>
                <a href="./synology72_%7Bversion%7D_armv8.spk">arm</a>
                """.getBytes(StandardCharsets.UTF_8);
            }
        };
        UpstreamWorkflowSpkSources sources = new UpstreamWorkflowSpkSources();
        ReflectionTestUtils.setField(sources, "client", client);
        assertEquals("https://vendor.example/synology72_4.9.3.0_x86_64.spk",
            sources.discover(page.toString(), "_x86_64.spk", "4.9.3.0"));
        assertEquals("https://vendor.example/synology72_4.9.3.0_x86_64.spk",
            sources.discover(page.toString(),
                "synology72_{version}_x86_64.spk",
                "4.9.3.0"));
        assertEquals("https://vendor.example/synology72_4.9.3.0_armv8.spk",
            sources.discover(page.toString(), "_armv8.spk", "4.9.3.0"));
        assertThrows(UpstreamException.class, () ->
            sources.discover(page.toString(), "_armv8.spk", "4.9.3.0/evil"));
    }

    @Test
    void reusesSavedCatalogAndConfirmsExactVersionDigestAndTarget() throws Exception {
        String address = "https://catalog.example/";
        String md5 = "b".repeat(32);
        ExternalCatalogTargetDto target = new ExternalCatalogTargetDto("synology_geminilake_920+",
            "geminilake",
            "7.4-90080");
        ExternalPackageDto older = new ExternalPackageDto("demo",
            "1.9-1",
            "Demo",
            address + "old.spk",
            100L,
            "a".repeat(32));
        ExternalPackageDto current = new ExternalPackageDto("demo",
            "1.10-1",
            "Demo",
            address + "new.spk",
            100L,
            md5);
        ExternalCatalogMatchDto selected = new ExternalCatalogMatchDto(current,
            target.arch(),
            List.of(target));
        SpkArtifactDto artifact = new SpkArtifactDto();
        AtomicReference<List<ExternalCatalogMatchDto>> matches =
            new AtomicReference<>(List.of(new ExternalCatalogMatchDto(older,
                        target.arch(),
                        List.of(target)),
                    selected));
        AtomicReference<Boolean> useDownloadToken = new AtomicReference<>(false);
        ExternalSourceConfigServiceImpl catalog =
            new ExternalSourceConfigServiceImpl() {
                @Override
                public List<ExternalSourceConfigDto> list() {
                    return List.of(new ExternalSourceConfigDto("source",
                            "Catalog",
                            address,
                            target.firmware()));
                }

                @Override
                public List<ExternalCatalogMatchDto> queryMatrix(String id,
                    List<ExternalCatalogTargetDto> targets) {
                    assertEquals("source", id);
                    assertEquals(List.of(target), targets);
                    return matches.get();
                }

                @Override
                public SpkArtifactDto importScheduledDraft(String id,
                    String url,
                    ExternalMatrixSelectionDto selection) {
                    assertEquals("source", id);
                    assertEquals(address, url);
                    assertEquals(new ExternalMatrixSelectionDto(target,
                            "demo",
                            "1.10-1",
                            md5,
                            100L,
                            useDownloadToken.get()),
                        selection);
                    return artifact;
                }
            };
        UpstreamWorkflowSpkSources sources = new UpstreamWorkflowSpkSources();
        ReflectionTestUtils.setField(sources, "catalogs", catalog);
        assertSame(artifact,
            sources.fromCatalog("source", address, "demo", target, false));
        useDownloadToken.set(true);
        assertSame(artifact,
            sources.fromCatalog("source", address, "demo", target, true));
        matches.set(List.of(selected, selected));
        assertThrows(UpstreamException.class, () ->
            sources.fromCatalog("source", address, "demo", target, false));
    }

    @Test
    void rejectsDownloadWithoutPinnedShaBeforeAccessingHost() {
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            public void download(URI uri, Path destination, Long expectedSize) {
                throw new AssertionError("invalid digest should stop the download");
            }
        };
        UpstreamWorkflowSpkSources sources = new UpstreamWorkflowSpkSources();
        ReflectionTestUtils.setField(sources, "client", client);
        assertThrows(UpstreamException.class, () ->
            sources.fetch("https://vendor.example/example.spk", "invalid"));
    }
}
