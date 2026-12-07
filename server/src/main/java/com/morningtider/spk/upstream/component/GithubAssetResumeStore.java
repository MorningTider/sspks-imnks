package com.morningtider.spk.upstream.component;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

/**
 * 保留尚未完成校验的附件分段，按完整附件摘要和字节数隔离。
 */
final class GithubAssetResumeStore {

    private static final String DIRECTORY_PATTERN = "[a-f0-9]{64}-[0-9]{1,10}";
    private static final long DISK_RESERVE = 2L * 1024 * 1024 * 1024;
    private static final Duration RETENTION = Duration.ofHours(24);

    private GithubAssetResumeStore() {}

    static void use(Path root,
        String digest,
        long size,
        Transfer transfer) throws IOException {
        Files.createDirectories(root);
        prune(root);
        String key = digest + "-" + size;
        Path entry = root.resolve(key);
        try (FileChannel channel = lockChannel(root, key);
            FileLock lock = tryLock(channel)) {
            if (lock == null) {
                throw new SocketTimeoutException("GitHub asset download is already active");
            }
            if (Files.getFileStore(root).getUsableSpace() - DISK_RESERVE < size) {
                throw new IOException("Insufficient disk space for GitHub asset download");
            }
            Files.createDirectories(entry);
            Files.setLastModifiedTime(entry, FileTime.from(Instant.now()));
            try {
                transfer.run(entry);
                remove(entry);
            } catch (UpstreamException failure) {
                if (UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY.getCode().equals(failure.getErrorCode())) {
                    remove(entry);
                }
                throw failure;
            }
        }
    }

    static void remove(Path entry) throws IOException {
        try (Stream<Path> children = Files.list(entry)) {
            for (Path part : children.toList()) {
                Files.deleteIfExists(part);
            }
        }
        Files.deleteIfExists(entry);
    }

    private static void prune(Path root) throws IOException {
        Instant cutoff = Instant.now().minus(RETENTION);
        try (Stream<Path> entries = Files.list(root)) {
            for (Path entry : entries.toList()) {
                String key = entry.getFileName().toString();
                if (!key.matches(DIRECTORY_PATTERN)) {
                    continue;
                }
                try (FileChannel channel = lockChannel(root, key);
                    FileLock lock = tryLock(channel)) {
                    if (lock != null &&
                        Files.isDirectory(entry) &&
                        Files.getLastModifiedTime(entry)
                            .toInstant()
                            .isBefore(cutoff)) {
                        remove(entry);
                    }
                }
            }
        }
    }

    private static FileChannel lockChannel(Path root,
        String key) throws IOException {
        String stripe = key.substring(0, 1);
        return FileChannel.open(root.resolve("lock-" + stripe),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE);
    }

    private static FileLock tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException runningInProcess) {
            return null;
        }
    }

    @FunctionalInterface
    interface Transfer {
        void run(Path entry) throws IOException;
    }
}
