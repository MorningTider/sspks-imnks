package com.morningtider.spk.diff.service.impl;

import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.diff.dto.ArtifactDiffDto;
import com.morningtider.spk.diff.dto.ArtifactDiffDto.Change;
import com.morningtider.spk.diff.dto.ArtifactDiffDto.Entry;
import com.morningtider.spk.diff.exception.DiffErrorCode;
import com.morningtider.spk.diff.exception.DiffException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.input.CloseShieldInputStream;

/**
 * 流式读取外层 SPK 和一层应用归档。只记录文件指纹，不落盘、不解析链接目标。
 */
final class SpkDiffIndex {

    private static final long MAX_TAR_BYTES = 4L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 50000;
    private static final int MAX_NAMES = 8 * 1024 * 1024;
    private static final String PAYLOAD = "package.tgz";
    private static final String DEPENDENCIES = "conf/PKG_DEPS";
    private static final String PACKAGE_ID =
        "[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}";
    private static final Pattern DEPENDENCY = Pattern.compile("(" + PACKAGE_ID + ")(?:\\s*(?:>=|<=|>|<|=)\\s*[0-9]+(?:[._-][0-9]+)*)?");
    private static final Pattern SECTION = Pattern.compile("\\[\\s*(" + PACKAGE_ID + ")\\s*]");
    private final String sha256;
    private final Map<String, Entry> entries = new TreeMap<>();
    private final Set<String> dependencyIds = new TreeSet<>();
    private Map<String, String> info;
    private boolean namesComplete = true;
    private int nameBudget = MAX_NAMES;
    private int remainingEntries = MAX_ENTRIES;

    private SpkDiffIndex(String sha256) {
        this.sha256 = sha256;
    }

    static SpkDiffIndex read(Path file, String sha256) throws IOException {
        SpkDiffIndex index = new SpkDiffIndex(sha256);
        try (InputStream input = Files.newInputStream(file,
                LinkOption.NOFOLLOW_LINKS)) {
            index.scan(input, false);
        }
        if (index.info == null || !index.entries.containsKey(PAYLOAD)) throw new DiffException(DiffErrorCode.FILE_INVALID);
        if (!index.entries.containsKey(DEPENDENCIES)) index.readDependencyNames(index.info.get("install_dep_packages"));
        return index;
    }

    private void scan(InputStream input, boolean nested) throws IOException {
        try (TarBudget limited = new TarBudget(input, MAX_TAR_BYTES);
            TarArchiveInputStream tar = new TarArchiveInputStream(limited)) {
            TarArchiveEntry member;
            while ((member = limited.next(tar)) != null) {
                if (--remainingEntries < 0) throw new DiffException(DiffErrorCode.LIMIT_EXCEEDED);
                if (!member.isCheckSumOK() ||
                    member.isSparse() ||
                    !tar.canReadEntryData(member)) throw new DiffException(DiffErrorCode.FILE_INVALID);
                String name = member.getName();
                Path path = Path.of(name);
                if (path.isAbsolute() ||
                    name.chars().anyMatch(Character::isISOControl)) throw new DiffException(DiffErrorCode.FILE_INVALID);
                for (Path part : path) {
                    if ("..".equals(part.toString())) throw new DiffException(DiffErrorCode.FILE_INVALID);
                }
                String relative = path.normalize().toString();
                if (relative.isEmpty() && member.isDirectory()) continue;
                if (relative.isEmpty()) throw new DiffException(DiffErrorCode.FILE_INVALID);
                String key = nested ? PAYLOAD + "/" + relative : relative;
                nameBudget -= key.length();
                if (nameBudget < 0 || key.length() > 1024) throw new DiffException(DiffErrorCode.LIMIT_EXCEEDED);
                if (entries.containsKey(key) ||
                    (!nested && key.startsWith(PAYLOAD + "/"))) throw new DiffException(DiffErrorCode.FILE_INVALID);
                String type = kind(member);
                String hash;
                if (!nested && (key.equals("INFO") || key.equals(DEPENDENCIES))) {
                    if (!type.equals("FILE") || member.getSize() > 65536) throw new DiffException(DiffErrorCode.FILE_INVALID);
                    byte[] bytes = tar.readNBytes((int) member.getSize());
                    String text = new String(bytes, StandardCharsets.UTF_8);
                    if (key.equals("INFO")) info = SpkInspector.inspectInfo(text);
                    else readDependencySections(text);
                    hash = DigestUtils.sha256Hex(bytes);
                } else if (!nested && key.equals(PAYLOAD)) {
                    if (!type.equals("FILE")) throw new DiffException(DiffErrorCode.FILE_INVALID);
                    hash = scanPayload(tar);
                } else if (member.isLink() || member.isSymbolicLink()) {
                    hash = DigestUtils.sha256Hex(member.getLinkName());
                } else {
                    hash = member.isDirectory()
                        ? null
                        : DigestUtils.sha256Hex(tar);
                }
                entries.put(key,
                    new Entry(type,
                        Integer.toOctalString(member.getMode() & 07777),
                        member.getLongUserId(),
                        member.getLongGroupId(),
                        member.getSize(),
                        hash));
            }
            // TAR 结束后仍读取尾部，计入解压上限并验证压缩尾部校验和。
            limited.finish();
        }
    }

    private String scanPayload(TarArchiveInputStream outer) throws IOException {
        try (DigestInputStream digest = new DigestInputStream(CloseShieldInputStream.wrap(outer),
                DigestUtils.getSha256Digest());
            BufferedInputStream compressed = new BufferedInputStream(digest)) {
            compressed.mark(6);
            byte[] signature = compressed.readNBytes(6);
            compressed.reset();
            try (InputStream expanded = XZCompressorInputStream.matches(signature,
                    signature.length)
                    ? XZCompressorInputStream.builder()
                          .setInputStream(compressed)
                          .setDecompressConcatenated(true)
                          .setMemoryLimitKiB(65536)
                          .get()
                    : GzipCompressorInputStream.builder()
                          .setInputStream(compressed)
                          .setDecompressConcatenated(true)
                          .get()) {
                scan(expanded, true);
            }
            return HexFormat.of().formatHex(digest.getMessageDigest().digest());
        }
    }

    private static String kind(TarArchiveEntry member) {
        if (member.isDirectory()) return "DIRECTORY";
        if (member.isSymbolicLink()) return "SYMLINK";
        if (member.isLink()) return "HARDLINK";
        if (member.isFile() &&
            (member.getLinkFlag() == 0 || member.getLinkFlag() == '0')) return "FILE";
        throw new DiffException(DiffErrorCode.FILE_INVALID);
    }

    private void readDependencyNames(String declarations) {
        if (declarations == null || declarations.isBlank()) return;
        for (String token : declarations.split(":", -1)) {
            if (token.length() > 256) {
                namesComplete = false;
                continue;
            }
            Matcher match = DEPENDENCY.matcher(token.strip());
            if (match.matches()) dependencyIds.add(match.group(1));
            else namesComplete = false;
        }
    }

    private void readDependencySections(String text) {
        for (String line : text.replaceFirst("^\\uFEFF", "").split("\\R")) {
            String value = line.strip();
            if (value.startsWith("[")) {
                Matcher match = SECTION.matcher(value);
                if (match.matches()) dependencyIds.add(match.group(1));
                else namesComplete = false;
            }
        }
        if (dependencyIds.isEmpty()) namesComplete = false;
    }

    ArtifactDiffDto compareTo(SpkDiffIndex current) {
        if (!info.get("package").equals(current.info.get("package"))) throw new DiffException(DiffErrorCode.BASE_INVALID);
        List<Change> changes = new ArrayList<>();
        Set<String> paths = new TreeSet<>(entries.keySet());
        paths.addAll(current.entries.keySet());
        for (String path : paths) {
            Entry old = entries.get(path);
            Entry updated = current.entries.get(path);
            if (!Objects.equals(old, updated)) changes.add(new Change(path, group(path, current), old, updated));
        }
        Set<String> fields = new TreeSet<>(info.keySet());
        fields.addAll(current.info.keySet());
        fields.removeIf(key ->
            Objects.equals(info.get(key), current.info.get(key)));
        return new ArtifactDiffDto(sha256,
            current.sha256,
            changes,
            List.copyOf(fields),
            current.dependencyIds
                .stream()
                .filter(id -> !dependencyIds.contains(id))
                .toList(),
            dependencyIds
                .stream()
                .filter(id -> !current.dependencyIds.contains(id))
                .toList(),
            namesComplete && current.namesComplete);
    }

    private boolean menu(String path) {
        String root = info.get("dsmuidir");
        return (root != null &&
            !root.isBlank() &&
            (path.equals(PAYLOAD + "/" + root) ||
                path.startsWith(PAYLOAD + "/" + root + "/")));
    }

    private String group(String path, SpkDiffIndex current) {
        if (path.startsWith("scripts/")) return "SCRIPT";
        if (path.equals(DEPENDENCIES)) return "DEPENDENCY";
        if (path.equals("conf/privilege")) return "PRIVILEGE";
        if (menu(path) || current.menu(path)) return "MENU";
        if (path.startsWith(PAYLOAD + "/")) return "PAYLOAD";
        if (path.equals(PAYLOAD)) return "ARCHIVE";
        return "CONFIG";
    }

    /** 每次读取条目头时单独限制 PAX 元数据，累计预算覆盖文件、填充和尾部。 */
    static final class TarBudget extends InputStream {

        private final InputStream source;
        private long remaining;
        private long section;

        TarBudget(InputStream source, long maximum) {
            this.source = source;
            remaining = maximum;
            section = maximum;
        }

        TarArchiveEntry next(TarArchiveInputStream tar) throws IOException {
            section = 1024 * 1024;
            TarArchiveEntry entry = tar.getNextEntry();
            if (entry != null) {
                if (entry.getSize() < 0 || entry.getSize() > remaining) throw new DiffException(DiffErrorCode.LIMIT_EXCEEDED);
                section = entry.getSize();
            }
            return entry;
        }

        void finish() throws IOException {
            section = remaining;
            transferTo(OutputStream.nullOutputStream());
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(one[0]);
        }

        @Override
        public int read(byte[] bytes,
            int offset,
            int length) throws IOException {
            long budget = Math.min(remaining, section);
            int count = source.read(bytes,
                offset,
                (int) Math.min(length, Math.max(1, budget)));
            if (count > budget) throw new DiffException(DiffErrorCode.LIMIT_EXCEEDED);
            if (count > 0) {
                remaining -= count;
                section -= count;
            }
            return count;
        }
    }
}
