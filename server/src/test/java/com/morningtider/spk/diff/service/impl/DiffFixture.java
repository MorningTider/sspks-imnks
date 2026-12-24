package com.morningtider.spk.diff.service.impl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;

/** 同时覆盖 gzip 和 XZ 的离线测试安装包。 */
final class DiffFixture {

    private DiffFixture() {}

    static Path file(Path directory,
        String id,
        boolean update,
        String path) throws IOException {
        Path file = Files.createTempFile(directory, "pkg", ".spk");
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (OutputStream output = update
                ? new XZCompressorOutputStream(payload)
                : new GZIPOutputStream(payload);
            TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            write(tar, path, bytes("worker"), update ? 0755 : 0644);
            write(tar, "menu/config", bytes(update ? "item2" : "item1"), 0644);
            write(tar,
                update ? "added" : "deleted",
                bytes("secret-text"),
                0644);
        }
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(Files.newOutputStream(file))) {
            String info =
                "package=\"" +
                id +
                "\"\nversion=\"" +
                (update ? "1.1" : "1.0") +
                "\"\narch=\"noarch\"\ndsmuidir=\"menu\"\n" +
                "dsmappname=\"" +
                (update ? "new" : "old") +
                "\"\ninstall_dep_packages=\"" +
                (update ? "Ignored" : "Previous>=1.0:Keep") +
                "\"\n";
            write(tar, "package.tgz", payload.toByteArray(), 0644);
            write(tar, "INFO", bytes(info), 0644);
            if (update) write(tar,
                "conf/PKG_DEPS",
                bytes("[Keep]\n[Next]\npkg_min_ver=1.0\n"),
                0644);
            write(tar, "conf/privilege", bytes("secret-text" + update), 0644);
            write(tar,
                "scripts/preupgrade",
                bytes("secret-text" + update),
                0755);
        }
        return file;
    }

    private static byte[] bytes(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static void write(TarArchiveOutputStream tar,
        String path,
        byte[] data,
        int mode) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(path);
        entry.setMode(mode);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
