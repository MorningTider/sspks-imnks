package com.morningtider.spk.storage.service.impl;

import com.morningtider.spk.storage.component.StorageMonitor.Volume;
import com.morningtider.spk.storage.dto.StorageReportDto.Allocation;
import com.morningtider.spk.storage.dto.StorageReportDto.Usage;
import com.morningtider.spk.storage.entity.StorageRows.Logs;
import com.morningtider.spk.storage.entity.StorageRows.Owner;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 单次目录盘点。仅匹配平台文件格式，不跟随软链接，不读取文件正文，不据文件归属判断能否删除。
 */
final class StorageInventory {

    private static final Pattern BACKUP = Pattern.compile("sspks-[0-9]{8}T[0-9]{12}Z-[0-9a-f]{12}");
    private static final Pattern SPK = Pattern.compile("[A-Za-z0-9_-]{1,128}\\.spk");
    private static final Pattern DEPENDENCY = Pattern.compile("[0-9a-f]{64}\\.tar\\.gz");
    private static final Pattern IMAGE = Pattern.compile("[0-9a-f]{64}\\.tar");

    private record OwnerKey(String kind, String filename) {}

    private record Group(String kind,
        String projectId,
        String project,
        String worker) {}

    private final Map<OwnerKey, Owner> owners = new HashMap<>();
    private final Map<Group, Allocation> allocations = new HashMap<>();

    StorageInventory(List<Owner> files, List<Logs> logs) {
        for (Owner owner : files)
            owners.put(new OwnerKey(owner.kind(), owner.filename()), owner);
        for (Logs log : logs)
            add(new Group("LOG", log.projectId(), log.project(), log.worker()),
                log.entries(),
                log.bytes());
    }

    List<Allocation> allocations() {
        return allocations
            .values()
            .stream()
            .sorted(Comparator.comparingLong(Allocation::bytes).reversed())
            .toList();
    }

    private void add(Group group, long entries, long bytes) {
        Allocation previous = allocations.get(group);
        allocations.put(group,
            new Allocation(group.kind(),
                group.projectId(),
                group.project(),
                group.worker(),
                entries + (previous == null ? 0 : previous.entries()),
                bytes + (previous == null ? 0 : previous.bytes())));
    }

    Usage measure(Volume volume) {
        Scan scan = new Scan(volume);
        String note = volume.note();
        if (volume.freeBytes() != null) {
            try {
                if ("DATABASE".equals(volume.kind())) {
                    scan.database();
                } else {
                    Files.walkFileTree(volume.path(),
                        Set.of(),
                        scan.backup ? 3 : 1,
                        scan);
                }
                if (scan.incomplete) note =
                    "部分统计，已跳过不可读文件、链接或超出遍历上限的条目";
                if ("SPK".equals(volume.kind())) {
                    long missing = owners
                        .keySet()
                        .stream()
                        .filter(key -> "SPK".equals(key.kind()))
                        .count();
                    if (missing > 0) note +=
                        " 有 " + missing + " 个登记的 SPK 未核实";
                }
            } catch (IOException | SecurityException error) {
                note = "读取中断，仅显示已核实的部分";
            }
        }
        return new Usage(volume.kind(),
            volume.label(),
            volume.freeBytes() == null ? null : scan.bytes,
            volume.freeBytes() == null ? null : scan.files,
            volume.totalBytes(),
            volume.freeBytes(),
            volume.minimumGib(),
            volume.low(),
            note.strip());
    }

    private final class Scan extends SimpleFileVisitor<Path> {

        private final Volume volume;
        private final boolean backup;
        private long files;
        private long bytes;
        private int remaining = 100000;
        private boolean incomplete;

        Scan(Volume volume) {
            this.volume = volume;
            backup = "BACKUP".equals(volume.kind());
        }

        private void database() throws IOException {
            for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
                Path path = Path.of(volume.path() + suffix);
                if (!suffix.isEmpty() &&
                    Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) continue;
                visitFile(path,
                    Files.readAttributes(path,
                        BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS));
            }
        }

        @Override
        public FileVisitResult preVisitDirectory(Path path,
            BasicFileAttributes attrs) {
            if (!take()) return FileVisitResult.TERMINATE;
            if (volume.path().equals(path)) return FileVisitResult.CONTINUE;
            String name = path.getFileName().toString();
            boolean allowed = path.getParent().equals(volume.path())
                ? BACKUP.matcher(name).matches() &&
                  Files.isRegularFile(path.resolve("manifest.sha256"),
                      LinkOption.NOFOLLOW_LINKS)
                : "artifacts".equals(name) || "dependencies".equals(name);
            return allowed
                ? FileVisitResult.CONTINUE
                : FileVisitResult.SKIP_SUBTREE;
        }

        private boolean take() {
            if (--remaining >= 0) return true;
            incomplete = true;
            return false;
        }

        @Override
        public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
            if (!take()) return FileVisitResult.TERMINATE;
            String name = path.getFileName().toString();
            if (attrs.isSymbolicLink()) incomplete = true;
            if (!attrs.isRegularFile() || !matches(path, name)) return FileVisitResult.CONTINUE;
            files++;
            bytes += attrs.size();
            Owner owner = owners.remove(new OwnerKey(volume.kind(), name));
            Group group =
                owner == null
                    ? new Group(volume.kind(), null, null, null)
                    : new Group(volume.kind(),
                          owner.projectId(),
                          owner.project(),
                          owner.worker());
            add(group, 1, attrs.size());
            return FileVisitResult.CONTINUE;
        }

        private boolean matches(Path path, String name) {
            return switch (volume.kind()) {
                case "DATABASE" -> true;
                case "SPK" -> SPK.matcher(name).matches();
                case "DEPENDENCY" -> DEPENDENCY.matcher(name).matches();
                case "IMAGE" -> IMAGE.matcher(name).matches();
                case "BACKUP" -> switch (volume.path().relativize(path).getNameCount()) {
                    case 2 -> List.of("manifest.json",
                        "manifest.sha256",
                        "platform.db",
                        "settings.json").contains(name);
                    case 3 -> SPK.matcher(name).matches() ||
                        DEPENDENCY.matcher(name).matches();
                    default -> false;
                };
                default -> false;
            };
        }

        @Override
        public FileVisitResult visitFileFailed(Path path, IOException error) {
            incomplete = true;
            return take()
                ? FileVisitResult.CONTINUE
                : FileVisitResult.TERMINATE;
        }
    }
}
