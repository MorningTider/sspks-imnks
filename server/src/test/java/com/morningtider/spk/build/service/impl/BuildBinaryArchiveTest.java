package com.morningtider.spk.build.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.OperationFixtures;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class BuildBinaryArchiveTest {

    @Test
    void verifiesOriginalBinaryAndPreservesItsBytesInAReusableArchive(@TempDir Path directory) throws Exception {
        byte[] bytes = { 127, 'E', 'L', 'F', 0, (byte) 255 };
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String url = "https://artifacts.example/postgres";
        BuildDependencyArchiveServiceImpl archives =
            new BuildDependencyArchiveServiceImpl();
        ReflectionTestUtils.setField(archives,
            "directory",
            directory.toString());
        ReflectionTestUtils.setField(archives,
            "settings",
            OperationFixtures.settings(4096L));
        ReflectionTestUtils.setField(archives,
            "mirrors",
            new BuildDependencyMirrorClient() {
                @Override
                public <T> T read(String address,
                    BiFunction<InputStream, Long, T> read) {
                    assertEquals(url, address);
                    return read.apply(new ByteArrayInputStream(bytes),
                        (long) bytes.length);
                }
            });
        assertThrows(BuildException.class, () ->
            archives.fetchBinary(url, "0".repeat(64), "postgres"));
        assertThrows(BuildException.class, () ->
            archives.fetchBinary(url, digest, "../postgres"));
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
        BuildDependencyArchiveDto result = archives.fetchBinary(url,
            digest,
            "postgres");
        assertEquals(result.sha256(),
            archives.fetchBinary(url, digest, "postgres").sha256());
        Path saved = directory.resolve(result.sha256() + ".tar.gz");
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(saved)))) {
            TarArchiveEntry entry = tar.getNextEntry();
            assertEquals("postgres", entry.getName());
            assertEquals(0644, entry.getMode());
            assertArrayEquals(bytes, tar.readAllBytes());
            assertNull(tar.getNextEntry());
        }
    }
}
