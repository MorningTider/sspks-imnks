package com.morningtider.spk.build.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.EntryDigest;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.build.service.BuildLockedDependencyService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.stereotype.Service;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

/**
 * 将锁文件中已有摘要的 npm 包和 Python wheel 封装为可离线使用的归档。
 */
@Service
public class BuildLockedDependencyServiceImpl
    implements BuildLockedDependencyService
{

    private static final int MAX_ENTRIES = 2_000;
    private static final long MAX_LOCK_BYTES = 4L * 1024 * 1024;
    private static final long RESERVE_BYTES = 512L * 1024 * 1024;
    private static final String MANIFEST_NAME = ".spk-dependencies.json";
    private static final Pattern PYTHON = Pattern.compile("cp3([0-9]{1,2})");
    private static final Pattern NPM_DIGEST = Pattern.compile("(sha512|sha384|sha256)-([A-Za-z0-9+/]+=*)");
    private static final Pattern WHEEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.+-]*-([A-Za-z0-9.]+)-([A-Za-z0-9.]+)-([A-Za-z0-9_.]+)[.]whl");

    @Resource
    private BuildDependencyArchiveService archives;

    @Resource
    private BuildDependencyMirrorClient mirrors;

    @Resource
    private ObjectMapper mapper;

    @Override
    public BuildDependencyArchiveDto npm(byte[] lock) {
        validateSize(lock);
        try {
            JsonNode document = mapper.readTree(lock);
            if (document == null ||
                !document.path("lockfileVersion").isIntegralNumber() ||
                !List.of(2, 3).contains(document.path("lockfileVersion").asInt()) ||
                !document.path("packages").isObject() ||
                !document.path("packages").path("").isObject()) {
                throw invalid();
            }
            Map<String, LockedFile> files = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> entries = document
                .path("packages")
                .properties()
                .iterator();
            while (entries.hasNext()) {
                Map.Entry<String, JsonNode> entry = entries.next();
                String path = entry.getKey();
                JsonNode pkg = entry.getValue();
                if ((!path.startsWith("node_modules/") &&
                        !path.contains("/node_modules/")) ||
                    pkg.path("link").asBoolean(false) ||
                    pkg.path("inBundle").asBoolean(false)) {
                    continue;
                }
                String url = pkg.path("resolved").asText();
                if (!fileName(url).endsWith(".tgz")) throw invalid();
                Matcher integrity = NPM_DIGEST.matcher(pkg.path("integrity").asText());
                if (!integrity.matches()) throw invalid();
                String algorithm = integrity.group(1);
                MessageDigest digest = digest(algorithm);
                byte[] hash = Base64.getDecoder().decode(integrity.group(2));
                if (hash.length != digest.getDigestLength()) throw invalid();
                String hex = HexFormat.of().formatHex(hash);
                String cache =
                    "_cacache/content-v2/" +
                    algorithm +
                    "/" +
                    hex.substring(0, 2) +
                    "/" +
                    hex.substring(2, 4) +
                    "/" +
                    hex.substring(4);
                add(files, new LockedFile(cache, url, algorithm, hex, null));
            }
            return bundle("npm", lock, null, null, false, files, List.of());
        } catch (IOException | IllegalArgumentException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_INVALID,
                error);
        }
    }

    @Override
    public BuildDependencyArchiveDto uv(byte[] lock,
        String platform,
        String python,
        boolean sourceFallback) {
        validateSize(lock);
        Matcher runtime = PYTHON.matcher(python);
        if (!runtime.matches() ||
            !List.of("linux-x86_64", "linux-aarch64").contains(platform)) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TARGET);
        }
        String architecture = platform.substring("linux-".length());
        int minor = Integer.parseInt(runtime.group(1));
        try {
            TomlParseResult document = Toml.parse(new String(lock, StandardCharsets.UTF_8));
            TomlArray packages = document.getArray("package");
            if (document.hasErrors() ||
                !Long.valueOf(1).equals(document.getLong("version")) ||
                packages == null) {
                throw invalid();
            }
            Map<String, LockedFile> files = new TreeMap<>();
            List<String> withoutWheel = new ArrayList<>();
            for (int index = 0; index < packages.size(); index++) {
                TomlTable pkg = packages.getTable(index);
                if (pkg == null) throw invalid();
                TomlTable source = pkg.getTable("source");
                if (source != null &&
                    (source.contains("virtual") ||
                        source.contains("editable") ||
                        source.contains("directory"))) {
                    continue;
                }
                boolean available = addWheels(files,
                    pkg.getArray("wheels"),
                    architecture,
                    minor);
                if (!available && sourceFallback) {
                    available = addSource(files, pkg.getTable("sdist"));
                }
                if (!available) {
                    withoutWheel.add(pkg.getString("name", () -> "") +
                            "==" +
                            pkg.getString("version", () -> ""));
                }
            }
            if (files.isEmpty() && !withoutWheel.isEmpty()) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TARGET);
            }
            return bundle("uv",
                lock,
                platform,
                python,
                sourceFallback,
                files,
                withoutWheel);
        } catch (IllegalArgumentException | IllegalStateException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_INVALID,
                error);
        }
    }

    private boolean addWheels(Map<String, LockedFile> files,
        TomlArray wheels,
        String architecture,
        int minor) {
        if (wheels == null) return false;
        boolean matched = false;
        for (int index = 0; index < wheels.size(); index++) {
            TomlTable wheel = wheels.getTable(index);
            String url = wheel.getString("url");
            if (url == null) continue;
            String name = fileName(url);
            if (!supportsWheel(name, architecture, minor)) continue;
            add(files, pythonArtifact(wheel, name, url));
            matched = true;
        }
        return matched;
    }

    private boolean addSource(Map<String, LockedFile> files, TomlTable source) {
        if (source == null) return false;
        String url = source.getString("url");
        if (url == null) return false;
        String name = fileName(url);
        if (!name.endsWith(".tar.gz") && !name.endsWith(".zip")) throw invalid();
        add(files, pythonArtifact(source, name, url));
        return true;
    }

    private static LockedFile pythonArtifact(TomlTable artifact,
        String name,
        String url) {
        String hash = artifact.getString("hash");
        Long bytes = artifact.getLong("size");
        if (hash == null ||
            !hash.matches("sha256:[a-f0-9]{64}") ||
            (bytes != null && bytes <= 0)) throw invalid();
        return new LockedFile(name, url, "sha256", hash.substring(7), bytes);
    }

    private static boolean supportsWheel(String name,
        String architecture,
        int minor) {
        Matcher tags = WHEEL.matcher(name);
        if (!tags.matches()) return false;
        boolean platform = Arrays.stream(tags.group(3).split("[.]")).anyMatch(tag ->
                "any".equals(tag) ||
                tag.equals("linux_" + architecture) ||
                (tag.startsWith("manylinux") &&
                    tag.endsWith("_" + architecture)));
        if (!platform) return false;
        List<String> abis = List.of(tags.group(2).split("[.]"));
        return Arrays.stream(tags.group(1).split("[.]")).anyMatch(tag -> {
            if (tag.equals("cp3" + minor) &&
                (abis.contains(tag) || abis.contains("none"))) return true;
            Matcher version = PYTHON.matcher(tag);
            if (abis.contains("abi3") && version.matches()) {
                return Integer.parseInt(version.group(1)) <= minor;
            }
            return (abis.contains("none") &&
                ("py3".equals(tag) ||
                    (tag.matches("py3[0-9]{1,2}") &&
                        Integer.parseInt(tag.substring(3)) <= minor)));
        });
    }

    private void add(Map<String, LockedFile> files, LockedFile file) {
        LockedFile previous = files.putIfAbsent(file.path(), file);
        if ((previous != null && !previous.hash().equals(file.hash())) ||
            files.size() > MAX_ENTRIES) {
            throw invalid();
        }
    }

    private BuildDependencyArchiveDto bundle(String resolver,
        byte[] lock,
        String target,
        String python,
        boolean sourceFallback,
        Map<String, LockedFile> files,
        List<String> unavailable) {
        BuildDependencyArchiveDto.Settings settings = archives.list();
        if (!settings.enabled()) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        BuildDependencyMirrorClient batch = mirrors.snapshot();
        long deadline = batch.deadline();
        try {
            byte[] manifest = mapper.writeValueAsBytes(new Manifest(resolver,
                    HexFormat.of().formatHex(digest("sha256").digest(lock)),
                    target,
                    python,
                    sourceFallback,
                    List.copyOf(files.values()),
                    unavailable));
            if (files
                    .values()
                    .stream()
                    .allMatch(file ->
                        batch.isUnauthenticatedRegistry(file.url()))) {
                List<EntryDigest> entries = new ArrayList<>();
                for (LockedFile file : files.values()) {
                    entries.add(new EntryDigest(file.path(),
                            file.bytes(),
                            digestAlgorithm(file.algorithm()),
                            file.hash()));
                }
                entries.add(new EntryDigest(MANIFEST_NAME,
                        manifest.length,
                        HexFormat.of().formatHex(digest("sha256").digest(manifest))));
                Optional<BuildDependencyArchiveDto> cached =
                    archives.findMatching(settings, entries);
                if (cached.isPresent()) {
                    return cached.get();
                }
            }
            Path file = Files.createTempFile("sspks-locked-dependencies-",
                ".tar.gz");
            try {
                long usable =
                    Files.getFileStore(file).getUsableSpace() - RESERVE_BYTES;
                if (usable <= 0) throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_SPACE);
                long limit = Math.min(settings.maxUploadBytes(), usable);
                try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                    long remaining = limit;
                    for (LockedFile item : files.values()) {
                        remaining -= addDownload(batch,
                            tar,
                            item,
                            remaining,
                            deadline);
                    }
                    writeEntry(tar, MANIFEST_NAME, manifest.length);
                    tar.write(manifest);
                    tar.closeArchiveEntry();
                }
                checkTime(deadline);
                try (InputStream content = Files.newInputStream(file)) {
                    return archives.upload(content, Files.size(file), null);
                }
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException error) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                error);
        }
    }

    private long addDownload(BuildDependencyMirrorClient batch,
        TarArchiveOutputStream tar,
        LockedFile file,
        long limit,
        long deadline) {
        checkTime(deadline);
        return batch.readRegistry(file.url(), (content, size) -> {
            if (size <= 0 || size > limit) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE);
            }
            if (file.bytes() != null && file.bytes().longValue() != size) throw integrityFailure();
            MessageDigest hash = digest(file.algorithm());
            try {
                writeEntry(tar, file.path(), size);
                byte[] buffer = new byte[64 * 1024];
                long count = 0;
                int read;
                while ((read = content.read(buffer)) != -1) {
                    checkTime(deadline);
                    count += read;
                    if (count > size) throw integrityFailure();
                    hash.update(buffer, 0, read);
                    tar.write(buffer, 0, read);
                }
                if (count != size ||
                    !file.hash().equals(HexFormat.of().formatHex(hash.digest()))) {
                    throw integrityFailure();
                }
                tar.closeArchiveEntry();
                return size;
            } catch (IOException error) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                    error);
            }
        });
    }

    private static void writeEntry(TarArchiveOutputStream tar,
        String name,
        long size) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(size);
        entry.setModTime(0);
        tar.putArchiveEntry(entry);
    }

    private static String fileName(String address) {
        URI uri = URI.create(address);
        String path = uri.getRawPath();
        if (!"https".equals(uri.getScheme()) ||
            uri.getHost() == null ||
            path == null ||
            uri.getUserInfo() != null ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null) {
            throw invalid();
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9_.+-]{0,254}")) throw invalid();
        return name;
    }

    private static void validateSize(byte[] lock) {
        if (lock.length == 0 || lock.length > MAX_LOCK_BYTES) throw invalid();
    }

    private static void checkTime(long deadline) {
        if (System.nanoTime() - deadline > 0) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_TIMEOUT);
        }
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(digestAlgorithm(algorithm));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String digestAlgorithm(String algorithm) {
        return "SHA-" + algorithm.substring(3);
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_INVALID);
    }

    private static BuildException integrityFailure() {
        return new BuildException(BuildErrorCode.BUILD_DEPENDENCY_LOCK_INTEGRITY);
    }

    private record LockedFile(String path,
        String url,
        String algorithm,
        String hash,
        Long bytes) {}

    private record Manifest(String resolver,
        String lockSha256,
        String target,
        String python,
        boolean sourceFallback,
        List<LockedFile> files,
        List<String> unavailable) {}
}
