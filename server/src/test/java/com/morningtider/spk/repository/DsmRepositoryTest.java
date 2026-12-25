package com.morningtider.spk.repository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.impl.PackageStoreImpl;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.component.DsmDownloadRouting;
import com.morningtider.spk.repository.controller.DsmRepositoryController;
import com.morningtider.spk.repository.mapper.SpkCatalogCreditMapper;
import com.morningtider.spk.repository.mapper.SpkDsmCategoryMapper;
import com.morningtider.spk.repository.service.impl.DsmRepositoryServiceImpl;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.service.ExternalFeedService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DsmRepositoryTest {

    @TempDir
    Path directory;

    @Test
    void returnsLatestCompatibleVersionWithOriginalProtocolFields() throws Exception {
        SpkArtifactDto old = artifact("old", "1.9-1", "7.0-40000");
        SpkArtifactDto latest = artifact("latest", "1.10-1", "7.2.1-69057");
        SpkArtifactDto future = artifact("future", "2.0-1", "7.3-80000");
        PackageStore store = store(List.of(old, latest, future));
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(Files.readAllBytes(directory.resolve("latest"))));

        mvc(store)
            .perform(get("/repository")
                    .param("unique", "synology_geminilake_920+")
                    .param("arch", "geminilake")
                    .param("major", "7")
                    .param("minor", "2")
                    .param("build", "69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages.length()").value(1))
            .andExpect(jsonPath("$.packages[0].package").value("demo"))
            .andExpect(jsonPath("$.packages[0].version").value("1.10-1"))
            .andExpect(jsonPath("$.packages[0].md5").value(checksum))
            .andExpect(jsonPath("$.packages[0].deppkgs").value("ContainerManager"))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example/downloads/latest.spk"));
    }

    @Test
    void offersOlderCompatiblePackageUntilMinimumDsmBuildIsReached() throws Exception {
        SpkArtifactDto previous = artifact("previous", "1.0-1", "7.0-40000");
        SpkArtifactDto update = artifact("update", "1.0-2", "7.2.1-69057");
        MockMvc catalog = mvc(store(List.of(update, previous)));

        catalog
            .perform(get("/repository")
                    .param("unique", "synology_geminilake_920+")
                    .param("arch", "geminilake")
                    .param("major", "7")
                    .param("minor", "2")
                    .param("build", "69056"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages.length()").value(1))
            .andExpect(jsonPath("$.packages[0].version").value("1.0-1"))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example/downloads/previous.spk"));
        catalog
            .perform(get("/repository")
                    .param("unique", "synology_geminilake_920+")
                    .param("arch", "geminilake")
                    .param("major", "7")
                    .param("minor", "2")
                    .param("build", "69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages.length()").value(1))
            .andExpect(jsonPath("$.packages[0].version").value("1.0-2"))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example/downloads/update.spk"));
    }

    @Test
    void webCompatibilityFilterUsesTheSameVersionRulesAsDsm() throws Exception {
        SpkArtifactDto invalid = artifact("invalid", "v2.0-1", "7.0-40000");
        SpkArtifactDto previous = artifact("previous", "1.0-1", "7.0-40000");
        SpkArtifactDto update = artifact("update", "1.0-2", "7.0-40000");

        mvc(store(List.of(invalid, previous, update)))
            .perform(get("/api/public/packages/ds920-plus").param("firmware",
                    "7.2-69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].id").value("update"))
            .andExpect(jsonPath("$.data[1].id").value("previous"));
    }

    @Test
    void filtersByRequestedModelAndChipFamily() throws Exception {
        MockMvc catalog = mvc(store(List.of(artifact("other",
                        "3.0",
                        "7.0-40000",
                        "noarch",
                        "model=\"synology_geminilake_920+\""),
                    artifact("arm", "2.0", "7.0-40000", "armv8", ""),
                    artifact("intel", "1.0", "7.0-40000", "x86_64", ""))));
        for (String[] target : List.of(new String[] { "synology_geminilake_720+", "geminilake", "1.0" },
            new String[] { "synology_r1000_923+", "r1000", "1.0" },
            new String[] { "synology_rtd1619b_223", "rtd1619b", "2.0" })) {
            catalog
                .perform(get("/repository")
                        .param("unique", target[0])
                        .param("arch", target[1])
                        .param("major", "7")
                        .param("minor", "2")
                        .param("build", "69057"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packages[0].version").value(target[2]));
        }
        catalog
            .perform(get("/repository")
                    .param("unique", "synology_geminilake_720+")
                    .param("arch", "rtd1619b")
                    .param("major", "7")
                    .param("minor", "2")
                    .param("build", "69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages").isEmpty());
    }

    @Test
    void rejectsExcludedPackagesAndPrefersDeviceSpecificBuildAtSameVersion() throws Exception {
        SpkArtifactDto generic = artifact("generic",
            "2.0-1",
            "7.0-40000",
            "noarch",
            "");
        SpkArtifactDto specific = artifact("specific",
            "2.0-1",
            "7.0-40000",
            "geminilake",
            "");
        SpkArtifactDto excluded = artifact("excluded",
            "3.0-1",
            "7.0-40000",
            "noarch",
            "exclude_arch=\"armv8 x86_64\"");
        SpkArtifactDto expired = artifact("expired",
            "4.0-1",
            "7.0-40000",
            "geminilake",
            "os_max_ver=\"7.2-68000\"");
        SpkArtifactDto beta = artifact("beta",
            "5.0-1",
            "7.0-40000",
            "geminilake",
            "beta=\" YES \"");
        mvc(store(List.of(generic, specific, excluded, expired, beta)))
            .perform(get("/repository")
                    .param("unique", "synology_geminilake_920+")
                    .param("arch", "geminilake")
                    .param("major", "7")
                    .param("minor", "2")
                    .param("build", "69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages.length()").value(1))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example/downloads/specific.spk"));
    }

    private PackageStore store(List<SpkArtifactDto> published) {
        return new PackageStoreImpl() {
            @Override
            public List<SpkArtifactDto> list(boolean publishedOnly) {
                return publishedOnly ? published : List.of();
            }

            @Override
            public Path catalogFile(String id) {
                return directory.resolve(id);
            }
        };
    }

    private MockMvc mvc(PackageStore store) {
        DsmRepositoryServiceImpl service = new DsmRepositoryServiceImpl();
        ReflectionTestUtils.setField(service, "packages", store);
        ExternalFeedService feeds = mock(ExternalFeedService.class);
        when(feeds.resolve(anyString(), anyString(), any())).thenReturn(new ExternalFeedResultDto(List.of(), List.of()));
        ReflectionTestUtils.setField(service, "externalFeeds", feeds);
        DsmArtifactIndex index = new DsmArtifactIndex();
        ReflectionTestUtils.setField(index, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(service,
            "credits",
            mock(SpkCatalogCreditMapper.class));
        ReflectionTestUtils.setField(service,
            "categoryMapper",
            mock(SpkDsmCategoryMapper.class));
        ReflectionTestUtils.setField(service, "artifactIndex", index);
        DsmRepositoryController controller = new DsmRepositoryController();
        DsmDownloadRouting routing = new DsmDownloadRouting();
        ReflectionTestUtils.setField(routing,
            "publicBase",
            "https://spk.example/");
        ReflectionTestUtils.setField(controller, "routing", routing);
        ReflectionTestUtils.setField(controller, "repositoryService", service);
        ReflectionTestUtils.setField(controller,
            "baseUrl",
            "https://spk.example/");
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    // prettier-ignore
    private SpkArtifactDto artifact(String id
            , String version
            , String minimum) throws Exception {
        return artifact(id, version, minimum, "geminilake", "");
    }

    // prettier-ignore
    private SpkArtifactDto artifact(String id
            , String version
            , String minimum
            , String architecture
            , String additionalInfo) throws Exception {
        Path file = directory.resolve(id);
        String metadata = """
            package="demo"
            version="%s"
            arch="%s"
            os_min_ver="%s"
            install_dep_packages="ContainerManager"
            %s
            """.formatted(version, architecture, minimum, additionalInfo);
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(Files.newOutputStream(file))) {
            writeEntry(tar, "INFO", metadata.getBytes(StandardCharsets.UTF_8));
            writeEntry(tar, "package.tgz", new byte[] { 0 });
        }
        SpkArtifactDto artifact = new SpkArtifactDto();
        artifact.setId(id);
        artifact.setPackageId("demo");
        artifact.setDisplayName("Demo");
        artifact.setVersion(version);
        artifact.setSizeBytes(Files.size(file));
        artifact.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
        return artifact;
    }

    private void writeEntry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws Exception {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
