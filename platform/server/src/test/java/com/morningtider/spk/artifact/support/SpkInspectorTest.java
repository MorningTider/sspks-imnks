package com.morningtider.spk.artifact.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpkInspectorTest {

    @TempDir
    Path dir;

    Path archive(String name, String info) throws Exception {
        Path p = dir.resolve("test.spk");
        try (
            TarArchiveOutputStream tar = new TarArchiveOutputStream(
                Files.newOutputStream(p)
            )
        ) {
            byte[] bytes = info.getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry entry = new TarArchiveEntry(name);
            entry.setSize(bytes.length);
            tar.putArchiveEntry(entry);
            tar.write(bytes);
            tar.closeArchiveEntry();
            entry = new TarArchiveEntry("package.tgz");
            entry.setSize(1);
            tar.putArchiveEntry(entry);
            tar.write(0);
            tar.closeArchiveEntry();
        }
        return p;
    }

    @Test
    void acceptsCompatibleMetadata() throws Exception {
        assertEquals(
            "demo",
            SpkInspector.inspect(
                archive(
                    "INFO",
                    "package=\"demo\"\nversion=\"1.0-1\"\narch=\"x86_64\"\n"
                )
            ).get("package")
        );
    }

    @Test
    void rejectsTraversal() throws Exception {
        assertThrows(IOException.class, () ->
            SpkInspector.inspect(archive("../INFO", "x"))
        );
    }

    @Test
    void rejectsArmPackage() throws Exception {
        assertThrows(IOException.class, () ->
            SpkInspector.inspect(
                archive(
                    "INFO",
                    "package=\"demo\"\nversion=\"1\"\narch=\"armv8\""
                )
            )
        );
    }
}
