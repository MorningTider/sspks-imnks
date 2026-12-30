package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 以内容摘要命名不可变 Worker 副本。只在专用私有目录内创建临时文件并原子发布。
 */
@Component
class NetworkCatalogFiles {

    static final int LIMIT = 65536;
    private static final String DIRECTORY = "rwx------";
    private static final String FILE = "rw-------";

    @Value("${SPK_NETWORK_CATALOG_DIR:}")
    private String directory;

    boolean enabled() {
        return !directory.isBlank();
    }

    private static void verify(Path path,
        boolean directory) throws IOException {
        PosixFileAttributes attrs = Files.readAttributes(path,
            PosixFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        UserPrincipal account = path
            .getFileSystem()
            .getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
        int mode = (int) Files.getAttribute(path,
            "unix:mode",
            LinkOption.NOFOLLOW_LINKS);
        if (!account.equals(attrs.owner()) ||
            (mode & 07777) != (directory ? 0700 : 0600) ||
            !(directory
                ? attrs.isDirectory()
                : attrs.isRegularFile() &&
                  attrs.size() <= LIMIT &&
                  (int) Files.getAttribute(path,
                      "unix:nlink",
                      LinkOption.NOFOLLOW_LINKS) == 1)) throw error();
    }

    private Path root() throws IOException {
        Path path = Path.of(directory);
        if (!path.isAbsolute() || !path.normalize().equals(path)) throw error();
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(path,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(DIRECTORY)));
        }
        verify(path, true);
        return path;
    }

    private static void check(Path target, byte[] content) throws IOException {
        verify(target, false);
        try (InputStream input = Files.newInputStream(target,
                LinkOption.NOFOLLOW_LINKS)) {
            if (!Arrays.equals(content, input.readNBytes(LIMIT + 1))) throw error();
        }
    }

    // 启动时按数据库重建丢失的文件。现有文件若被篡改，保留现场并中止。
    void publish(String digest, byte[] content) {
        if (!enabled()) throw new BuildException(BuildErrorCode.NETWORK_CATALOG_DISABLED);
        if (content.length == 0 ||
            content.length > LIMIT ||
            !digest.matches("[0-9a-f]{64}")) throw error();
        try {
            Path root = root();
            Path target = root.resolve(digest + ".json");
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                Path temp = Files.createTempFile(root,
                    ".network-",
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(FILE)));
                try {
                    verify(temp, false);
                    try (FileChannel channel = FileChannel.open(temp,
                            StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS)) {
                        ByteBuffer bytes = ByteBuffer.wrap(content);
                        while (bytes.hasRemaining()) channel.write(bytes);
                        channel.force(true);
                    }
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            check(target, content);
        } catch (IOException
            | UnsupportedOperationException
            | IllegalArgumentException
            | SecurityException failure) {
            throw new BuildException(BuildErrorCode.NETWORK_CATALOG_STORAGE,
                failure);
        }
    }

    private static BuildException error() {
        return new BuildException(BuildErrorCode.NETWORK_CATALOG_STORAGE);
    }
}
