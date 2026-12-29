package com.morningtider.spk.signing.component;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import com.sun.security.auth.module.UnixSystem;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * 仅服务端可访问的签名主密钥文件。受管文件与 SQLite 一起持久化，备份工具只复制数据库和制品。
 */
final class SigningKeyFile {

    private static final String PREFIX = "jdbc:sqlite:";

    private SigningKeyFile() {}

    static Path managed(String url) throws IOException {
        if (url == null || !url.startsWith(PREFIX)) throw new IOException();
        String location = url.substring(PREFIX.length());
        if (location.isBlank() ||
            location.startsWith(":") ||
            location.startsWith("file:") ||
            location.contains("?")) throw new IOException();
        Path database = Path.of(location).toAbsolutePath().normalize();
        if (!Files.isRegularFile(database, NOFOLLOW_LINKS)) throw new IOException();
        Path data = database.getParent();
        checkDirectory(data, false);
        return data.resolve(".sspks-signing/master.key");
    }

    private static long attribute(Path path, String field) throws IOException {
        return ((Number) Files.getAttribute(path, "unix:" + field, NOFOLLOW_LINKS)).longValue();
    }

    private static void checkDirectory(Path directory,
        boolean restricted) throws IOException {
        if (directory == null ||
            !directory.isAbsolute() ||
            !directory.equals(directory.toRealPath()) ||
            !Files.isDirectory(directory, NOFOLLOW_LINKS) ||
            attribute(directory, "uid") != new UnixSystem().getUid()) throw new IOException();
        long mode = attribute(directory, "mode") & 07777;
        if (restricted ? mode != 0700 : (mode & 0022) != 0) throw new IOException();
    }

    static String read(Path file) throws IOException {
        checkDirectory(file.getParent(), true);
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) ||
            attribute(file, "uid") != new UnixSystem().getUid() ||
            (attribute(file, "mode") & 07777) != 0600 ||
            attribute(file, "nlink") != 1) throw new IOException();
        try (InputStream in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(65);
            try {
                if (bytes.length != 64) throw new IOException();
                String value = new String(bytes, StandardCharsets.US_ASCII);
                if (!value.matches("[0-9a-fA-F]{64}")) throw new IOException();
                return value;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    private static void sync(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory,
                READ,
                NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }

    static void create(Path file, SecureRandom random) throws IOException {
        Path directory = file.getParent();
        try {
            Files.createDirectory(directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            sync(directory.getParent());
        } catch (FileAlreadyExistsException existing) {
            // 多个进程可同时到达，下面逐次复核目录归属和权限。
        }
        checkDirectory(directory, true);
        Path temporary = Files.createTempFile(directory,
            ".pending-",
            ".key",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        byte[] encoded = HexFormat.of()
            .formatHex(bytes)
            .getBytes(StandardCharsets.US_ASCII);
        try {
            try (FileChannel output = FileChannel.open(temporary,
                    WRITE,
                    NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                while (buffer.hasRemaining()) output.write(buffer);
                output.force(true);
            }
            // 同卷排他发布，已有目标（包括悬空链接）绝不替换。原子重命名可能覆盖目标。
            Files.createLink(file, temporary);
        } finally {
            Arrays.fill(bytes, (byte) 0);
            Arrays.fill(encoded, (byte) 0);
            Files.delete(temporary);
        }
        sync(directory);
        read(file);
    }
}
