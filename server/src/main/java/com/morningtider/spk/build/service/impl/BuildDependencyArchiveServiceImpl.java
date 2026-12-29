package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.EntryDigest;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Settings;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 以内容摘要保存和查询可信构建依赖归档。
 */
@Service
public class BuildDependencyArchiveServiceImpl
    implements BuildDependencyArchiveService
{

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String SUFFIX = ".tar.gz";
    private static final long DISK_RESERVE = 2L * 1024 * 1024 * 1024;
    private static final long MAX_EXPANDED_BYTES = 4L * 1024 * 1024 * 1024;
    private static final long TAR_HEADER_LIMIT = 1024L * 1024;
    private static final int ENTRY_LIMIT = 250_000;

    @Resource
    private BuildDependencyMirrorClient mirrors;

    @Value("${SPK_BUILD_DEPENDENCY_ARCHIVES:}")
    private String directory;

    @Resource
    private PlatformSettingsService settings;

    @Override
    public Settings list() {
        long maxUploadBytes = settings.operations().dependencyUploadBytes();
        if (directory.isBlank()) {
            return new Settings(false,
                maxUploadBytes,
                List.of(),
                mirrors.mirrors(),
                mirrors.usesProxy());
        }
        try (Stream<Path> paths = Files.list(storage())) {
            List<BuildDependencyArchiveDto> archives = paths
                .filter(path ->
                        validName(path) &&
                        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .map(this::metadata)
                .sorted(Comparator.comparing(BuildDependencyArchiveDto::importedAt)
                        .reversed()
                        .thenComparing(BuildDependencyArchiveDto::sha256))
                .limit(100)
                .toList();
            return new Settings(true,
                maxUploadBytes,
                archives,
                mirrors.mirrors(),
                mirrors.usesProxy());
        } catch (IOException | UncheckedIOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                error);
        }
    }

    @Override
    public Optional<BuildDependencyArchiveDto> findMatching(Settings settings,
        List<EntryDigest> entries) {
        Path root = storage();
        // 业务上传额度仅约束新写入，复核既有归档仍须遵守部署上限。
        long hardLimit = this.settings
            .operationLimits()
            .dependencyUploadBytes();
        // 缓存命中与管理台分页无关。按需遍历，不在内存中收集全部归档。
        try (Stream<Path> paths = Files.list(root)) {
            return paths
                .filter(path ->
                        validName(path) &&
                        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .map(this::metadata)
                .filter(archive ->
                        SHA256.matcher(archive.sha256()).matches() &&
                        archive.size() <= hardLimit &&
                        matches(root.resolve(archive.sha256() + SUFFIX),
                            archive,
                            entries))
                .findFirst();
        } catch (IOException | UncheckedIOException failure) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                failure);
        }
    }

    private boolean matches(Path path,
        BuildDependencyArchiveDto archive,
        List<EntryDigest> entries) {
        MessageDigest digest = digest("SHA-256");
        try (DigestInputStream compressed = new DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS),
                digest);
            ArchiveInput expanded = new ArchiveInput(new GZIPInputStream(compressed));
            TarArchiveInputStream tar = new TarArchiveInputStream(expanded)) {
            for (EntryDigest expected : entries) {
                expanded.limit(TAR_HEADER_LIMIT);
                TarArchiveEntry entry = tar.getNextEntry();
                if (entry == null ||
                    !expected.name().equals(entry.getName()) ||
                    entry.getSize() <= 0 ||
                    (expected.size() != null &&
                        entry.getSize() != expected.size()) ||
                    (entry.getLinkFlag() != 0 && entry.getLinkFlag() != '0') ||
                    entry.isSparse()) {
                    return false;
                }
                expanded.limit(entry.getSize());
                MessageDigest entryDigest = digest(expected.algorithm());
                new DigestInputStream(tar, entryDigest).transferTo(OutputStream.nullOutputStream());
                if (!expected
                        .hash()
                        .equals(HexFormat.of().formatHex(entryDigest.digest()))) {
                    return false;
                }
            }
            expanded.limit(TAR_HEADER_LIMIT);
            if (tar.getNextEntry() != null || Files.size(path) != archive.size()) {
                return false;
            }
            compressed.transferTo(OutputStream.nullOutputStream());
            return archive
                .sha256()
                .equals(HexFormat.of().formatHex(digest.digest()));
        } catch (IOException | IllegalArgumentException invalid) {
            return false;
        }
    }

    @Override
    public BuildDependencyArchiveDto fetch(String url, String expectedSha256) {
        if (expectedSha256 == null || !SHA256.matcher(expectedSha256).matches()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
        }
        storage();
        return mirrors.read(url, (input, size) ->
            upload(input, size, expectedSha256));
    }

    @Override
    public BuildDependencyArchiveDto fetchBinary(String url,
        String expectedSha256,
        String name) {
        if (expectedSha256 == null ||
            !SHA256.matcher(expectedSha256).matches() ||
            name == null ||
            !name.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,179}")) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
        }
        Path root = storage();
        return mirrors.read(url, (content, size) ->
            wrapBinary(root, content, size, name, expectedSha256));
    }

    private BuildDependencyArchiveDto wrapBinary(Path root,
        InputStream content,
        long size,
        String name,
        String expectedSha256) {
        if (size <= 0) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
        if (size > settings.operations().dependencyUploadBytes()) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE);
        try {
            if (Files.getFileStore(root).getUsableSpace() - DISK_RESERVE < size) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_SPACE);
            }
            Path staged = Files.createTempFile(root, ".binary-", ".tmp");
            try {
                MessageDigest sha256 = digest("SHA-256");
                try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(staged)))) {
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                    TarArchiveEntry entry = new TarArchiveEntry(name);
                    entry.setSize(size);
                    entry.setMode(0644);
                    entry.setModTime(0);
                    tar.putArchiveEntry(entry);
                    new DigestInputStream(content, sha256).transferTo(tar);
                    tar.closeArchiveEntry();
                }
                if (!expectedSha256.equals(HexFormat.of().formatHex(sha256.digest()))) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_DIGEST_MISMATCH);
                }
                try (InputStream wrapped = Files.newInputStream(staged)) {
                    return upload(wrapped, Files.size(staged), null);
                }
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                error);
        }
    }

    @Override
    public BuildDependencyArchiveDto upload(InputStream content,
        long size,
        String expectedSha256) {
        return store(content, size, expectedSha256, false, true);
    }

    @Override
    public BuildDependencyArchiveDto uploadApplication(InputStream content,
        long size) {
        return uploadApplication(content, size, null);
    }

    @Override
    public BuildDependencyArchiveDto uploadApplication(InputStream content,
        long size,
        String expectedSha256) {
        return store(content, size, expectedSha256, true, true);
    }

    @Override
    public String verifyApplication(InputStream content, long size) {
        return store(content, size, null, true, false).sha256();
    }

    private synchronized BuildDependencyArchiveDto store(InputStream content,
        long size,
        String expectedSha256,
        boolean application,
        boolean persist) {
        if (directory.isBlank()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        }
        if (size <= 0 ||
            (expectedSha256 != null &&
                !SHA256.matcher(expectedSha256).matches())) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
        }
        if (size > settings.operations().dependencyUploadBytes()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE);
        }
        Path root = storage();
        try {
            if (Files.getFileStore(root).getUsableSpace() - DISK_RESERVE < size) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_SPACE);
            }
            Path staged = Files.createTempFile(root, ".upload-", ".tmp");
            try {
                String sha256 = transfer(content, size, staged);
                if (expectedSha256 != null && !sha256.equals(expectedSha256)) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_DIGEST_MISMATCH);
                }
                validateArchive(staged, application);
                if (!persist) {
                    return new BuildDependencyArchiveDto(sha256, size, null);
                }
                Path target = root.resolve(sha256 + SUFFIX);
                Files.setPosixFilePermissions(staged,
                    PosixFilePermissions.fromString("rw-r-----"));
                try {
                    Files.createLink(target, staged);
                } catch (FileAlreadyExistsException duplicate) {
                    if (!Files.isRegularFile(target,
                            LinkOption.NOFOLLOW_LINKS) ||
                        Files.size(target) != size ||
                        Files.mismatch(staged, target) != -1) {
                        throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                            duplicate);
                    }
                }
                return metadata(target);
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                error);
        }
    }

    @Override
    public BuildDependencyArchiveDto describe(String sha256) {
        if (!SHA256.matcher(sha256).matches()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
        }
        Path path = storage().resolve(sha256 + SUFFIX);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INPUT_REQUIRED);
        }
        return metadata(path);
    }

    private Path storage() {
        Path root = Path.of(directory);
        if (!root.isAbsolute() ||
            !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isReadable(root) ||
            !Files.isWritable(root)) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        }
        return root;
    }

    private boolean validName(Path path) {
        String name = path.getFileName().toString();
        return (name.endsWith(SUFFIX) &&
            SHA256.matcher(name.substring(0, name.length() - SUFFIX.length())).matches());
    }

    private BuildDependencyArchiveDto metadata(Path path) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            return new BuildDependencyArchiveDto(path.getFileName().toString().substring(0, 64),
                attributes.size(),
                attributes.lastModifiedTime().toInstant());
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                error);
        }
    }

    private String transfer(InputStream content,
        long size,
        Path file) throws IOException {
        MessageDigest digest = digest("SHA-256");
        DigestInputStream source = new DigestInputStream(content, digest);
        try (OutputStream target = Files.newOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            long remaining = size;
            while (remaining > 0) {
                int read = source.read(buffer,
                    0,
                    (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
                }
                target.write(buffer, 0, read);
                remaining -= read;
            }
            if (source.read() != -1) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private void validateArchive(Path file, boolean application) {
        try (InputStream compressed = Files.newInputStream(file);
            ArchiveInput expanded = new ArchiveInput(new GZIPInputStream(compressed));
            TarArchiveInputStream tar = new TarArchiveInputStream(expanded)) {
            int count = 0;
            boolean populated = false;
            while (true) {
                expanded.limit(TAR_HEADER_LIMIT);
                TarArchiveEntry entry = tar.getNextEntry();
                if (entry == null) {
                    break;
                }
                Path name = Path.of(entry.getName());
                if (++count > ENTRY_LIMIT ||
                    entry.getSize() < 0 ||
                    name.isAbsolute() ||
                    name.normalize().startsWith("..") ||
                    (!entry.isDirectory() &&
                        ((entry.getLinkFlag() != 0 &&
                            entry.getLinkFlag() != '0' &&
                            !(application && safeApplicationLink(entry, name))) ||
                            entry.isSparse()))) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
                }
                expanded.limit(entry.getSize() + 512);
                tar.transferTo(OutputStream.nullOutputStream());
                populated |= entry.isFile();
            }
            expanded.transferTo(OutputStream.nullOutputStream());
            if (!populated) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID);
            }
        } catch (IOException | IllegalArgumentException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INVALID,
                error);
        }
    }

    private boolean safeApplicationLink(TarArchiveEntry entry, Path name) {
        if (!entry.isSymbolicLink() && !entry.isLink()) return false;
        Path target = Path.of(entry.getLinkName());
        Path parent = entry.isSymbolicLink() ? name.getParent() : null;
        return (!target.isAbsolute() &&
            !(parent == null ? target : parent.resolve(target))
                .normalize()
                .startsWith(".."));
    }

    private static final class ArchiveInput extends InputStream {

        private final InputStream source;
        private long totalRemaining = MAX_EXPANDED_BYTES;
        private long sectionRemaining;

        private ArchiveInput(InputStream input) {
            this.source = input;
        }

        private void limit(long length) {
            sectionRemaining = length;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int read = read(one, 0, 1);
            return read < 0 ? -1 : Byte.toUnsignedInt(one[0]);
        }

        @Override
        public int read(byte[] buffer,
            int offset,
            int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            long budget = Math.min(totalRemaining, sectionRemaining);
            int read = source.read(buffer,
                offset,
                (int) Math.min(length, Math.max(1, budget)));
            if (read > budget) {
                throw new IOException("Dependency archive exceeds validation limit");
            }
            if (read > 0) {
                totalRemaining -= read;
                sectionRemaining -= read;
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            source.close();
        }
    }
}
