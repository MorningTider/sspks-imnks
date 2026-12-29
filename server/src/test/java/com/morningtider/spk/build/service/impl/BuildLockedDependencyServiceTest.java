package com.morningtider.spk.build.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.OperationFixtures;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class BuildLockedDependencyServiceTest {

    @TempDir
    private Path storage;

    private final BuildLockedDependencyServiceImpl service =
        new BuildLockedDependencyServiceImpl();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, byte[]> registry = new HashMap<>();

    @BeforeEach
    void setUp() {
        BuildDependencyMirrorClient client = new BuildDependencyMirrorClient() {
            @Override
            public <T> T readRegistry(String address,
                BiFunction<InputStream, Long, T> read) {
                assertTrue(registry.containsKey(address),
                    "Unexpected download: " + address);
                byte[] bytes = registry.get(address);
                return read.apply(new ByteArrayInputStream(bytes),
                    (long) bytes.length);
            }
        };
        ReflectionTestUtils.setField(client, "allowedOrigins", "");
        ReflectionTestUtils.setField(client, "tokenConfiguration", "");
        ReflectionTestUtils.setField(client, "proxyAddress", "");
        client.configure();
        BuildDependencyArchiveServiceImpl archives =
            new BuildDependencyArchiveServiceImpl();
        ReflectionTestUtils.setField(archives, "directory", storage.toString());
        ReflectionTestUtils.setField(archives,
            "settings",
            OperationFixtures.settings(1024L * 1024));
        ReflectionTestUtils.setField(archives, "mirrors", client);
        ReflectionTestUtils.setField(service, "archives", archives);
        ReflectionTestUtils.setField(service, "mirrors", client);
        ReflectionTestUtils.setField(service, "mapper", mapper);
    }

    @Test
    void createsDeterministicNpmCacheAndRejectsAChangedPackage() throws Exception {
        String url = "https://registry.npmjs.org/fixture/-/fixture-1.0.0.tgz";
        byte[] fixture = "original npm package".getBytes(StandardCharsets.UTF_8);
        byte[] digest = MessageDigest.getInstance("SHA-512").digest(fixture);
        registry.put(url, fixture);
        byte[] lock = """
        {"lockfileVersion":3,"packages":{"":{},"node_modules/fixture":{
          "resolved":"%s","integrity":"sha512-%s"
        },"node_modules/workspace":{"link":true,"resolved":"packages/workspace"}}}
        """
            .formatted(url, Base64.getEncoder().encodeToString(digest))
            .getBytes(StandardCharsets.UTF_8);
        BuildDependencyArchiveDto archive = service.npm(lock);
        assertEquals(archive.sha256(), service.npm(lock).sha256());
        String hex = HexFormat.of().formatHex(digest);
        String key =
            "_cacache/content-v2/sha512/" +
            hex.substring(0, 2) +
            "/" +
            hex.substring(2, 4) +
            "/" +
            hex.substring(4);
        assertArrayEquals(fixture, entries(archive).get(key));
        Path original = storage.resolve(archive.sha256() + ".tar.gz");
        Files.setLastModifiedTime(original, FileTime.fromMillis(1000));
        for (int i = 0; i < 100; i++) {
            Files.writeString(storage.resolve("%064x.tar.gz".formatted(i)),
                "unrelated");
        }
        registry.clear();
        assertEquals(archive.sha256(), service.npm(lock).sha256());
        for (int i = 0; i < 100; i++) {
            Files.delete(storage.resolve("%064x.tar.gz".formatted(i)));
        }
        registry.put(url,
            "altered package file".getBytes(StandardCharsets.UTF_8));
        assertEquals(archive.sha256(), service.npm(lock).sha256());
        Files.delete(storage.resolve(archive.sha256() + ".tar.gz"));
        BuildException error = assertThrows(BuildException.class, () ->
            service.npm(lock));
        assertEquals(BuildErrorCode.BUILD_DEPENDENCY_LOCK_INTEGRITY.getCode(),
            error.getErrorCode());
        try (Stream<Path> archives = Files.list(storage)) {
            assertEquals(0, archives.count());
        }
    }

    @Test
    void selectsPythonWheelTagsAndIncludesAHashedSdistOnlyWhenRequested() throws Exception {
        String root = "https://files.pythonhosted.org/packages/";
        String wheel =
            "fixture-1.0-cp310-abi3-manylinux_2_17_x86_64.manylinux2014_x86_64.whl";
        String sdist = "sourceonly-2.0.tar.gz";
        byte[] fixture = "fixture x86 wheel".getBytes(StandardCharsets.UTF_8);
        byte[] source = "fixture source package".getBytes(StandardCharsets.UTF_8);
        registry.put(root + wheel, fixture);
        registry.put(root + sdist, source);
        byte[] lock = """
        version = 1
        revision = 5
        [[package]]
        name = "fixture"
        version = "1.0"
        wheels = [
            { url = "%s%s", hash = "sha256:%s", size = %d },
            { url = "%sfixture-1.0-cp314-cp314-manylinux_2_17_aarch64.whl", hash = "unused" },
            { url = "%sfixture-1.0-cp314-cp314-win_amd64.whl", hash = "unused" },
            { url = "%sfixture-1.0-cp313-cp313-manylinux_2_17_x86_64.whl", hash = "unused" }
        ]
        [[package]]
        name = "sourceonly"
        version = "2.0"
        sdist = { url = "%s%s", hash = "sha256:%s", size = %d }
        [[package]]
        name = "workspace"
        version = "1.0"
        source = { virtual = "." }
        """
            .formatted(root,
                wheel,
                sha256(fixture),
                fixture.length,
                root,
                root,
                root,
                root,
                sdist,
                sha256(source),
                source.length)
            .getBytes(StandardCharsets.UTF_8);
        BuildDependencyArchiveDto wheelsArchive = service.uv(lock,
            "linux-x86_64",
            "cp314",
            false);
        Map<String, byte[]> wheels = entries(wheelsArchive);
        assertArrayEquals(fixture, wheels.get(wheel));
        assertFalse(wheels.containsKey(sdist));
        JsonNode manifest = mapper.readTree(wheels.get(".spk-dependencies.json"));
        assertEquals("sourceonly==2.0",
            manifest.path("unavailable").path(0).asText());
        assertEquals(sha256(lock), manifest.path("lockSha256").asText());

        BuildDependencyArchiveDto sourcesArchive = service.uv(lock,
            "linux-x86_64",
            "cp314",
            true);
        Map<String, byte[]> withSources = entries(sourcesArchive);
        assertArrayEquals(source, withSources.get(sdist));
        assertTrue(mapper
                .readTree(withSources.get(".spk-dependencies.json"))
                .path("unavailable")
                .isEmpty());
        assertNotEquals(wheelsArchive.sha256(), sourcesArchive.sha256());
        registry.clear();
        assertEquals(wheelsArchive,
            service.uv(lock, "linux-x86_64", "cp314", false));
        assertEquals(sourcesArchive,
            service.uv(lock, "linux-x86_64", "cp314", true));
        BuildException error = assertThrows(BuildException.class, () ->
            service.uv(lock, "darwin-arm64", "cp314", true));
        assertEquals(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TARGET.getCode(),
            error.getErrorCode());
    }

    private Map<String, byte[]> entries(BuildDependencyArchiveDto archive) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (TarArchiveInputStream input = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(storage.resolve(archive.sha256() + ".tar.gz"))))) {
            TarArchiveEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                entries.put(entry.getName(), input.readAllBytes());
            }
        }
        return entries;
    }

    private String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
