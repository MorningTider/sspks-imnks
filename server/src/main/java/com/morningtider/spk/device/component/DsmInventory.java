package com.morningtider.spk.device.component;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceResourcesDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 解码只读采集协议，缺少结束标记、重复套件 ID 或字段错位时整批拒绝。
 */
public final class DsmInventory {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
    private static final Pattern PATH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*");

    private DsmInventory() {}

    /**
     * 校验路径并生成 SSH 固定脚本的位置参数。
     *
     * @param packageId 套件标识
     * @param paths 路径
     * @return 位置参数行
     */
    public static String pathRequest(String packageId, List<String> paths) {
        if (packageId == null ||
            !NAME.matcher(packageId).matches() ||
            paths == null ||
            paths.isEmpty() ||
            paths.size() > 64) {
            throw new DeviceException(DeviceErrorCode.INVALID_PATH);
        }
        StringBuilder arguments = new StringBuilder("set -- '")
            .append(packageId)
            .append("'");
        for (String path : paths) {
            if (path == null ||
                path.length() > 512 ||
                !PATH.matcher(path).matches()) {
                throw new DeviceException(DeviceErrorCode.INVALID_PATH);
            }
            arguments.append(" '").append(path).append("'");
        }
        return arguments.append("\n").toString();
    }

    /**
     * 验证每个路径的固定状态。
     *
     * @param paths 路径
     * @param output 脚本回传值
     * @return 路径与状态
     */
    public static Map<String, String> parsePaths(List<String> paths,
        String output) {
        List<String> values = output.lines().toList();
        if (values.size() != paths.size()) throw invalid();
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < values.size(); i++) {
            if (!Set.of("DIRECTORY",
                    "READ_ONLY_DIRECTORY",
                    "FILE",
                    "MISSING",
                    "UNSAFE",
                    "UNKNOWN").contains(values.get(i))) throw invalid();
            result.put(paths.get(i), values.get(i));
        }
        return result;
    }

    /**
     * 校验 SSH 或 Agent 采集的原始清单，解析为统一快照。
     *
     * @param output 只读采集脚本标准输出
     * @return 经完整性校验的设备快照
     */
    public static DeviceSnapshotDto parse(String output) {
        try {
            List<String> lines = output.lines().toList();
            if (lines.size() < 4 || !"END".equals(lines.getLast())) throw invalid();
            String[] header = fields(lines.get(0), "DSM", 3);
            DsmTarget device = DsmTarget.fromUnique(header[1]);
            if (device == null ||
                !header[2].matches("[0-9]{1,2}\\.[0-9]{1,2}-[0-9]{1,9}")) throw invalid();
            String space = fields(lines.get(1), "SPACE", 2)[1];
            Long capacity = space.isEmpty()
                ? null
                : Math.multiplyExact(Long.parseLong(space), 1024L);
            if (capacity != null && capacity < 0) throw invalid();
            int cursor = 2;
            Map<Integer, Set<String>> listeners = new TreeMap<>();
            while (cursor < lines.size() && lines.get(cursor).startsWith("TCP|")) {
                String[] tcp = fields(lines.get(cursor++), "TCP", 3);
                if (!tcp[1].matches("[a-fA-F0-9]{4}") ||
                    !tcp[2].matches("[0-9]{1,10}")) throw invalid();
                int port = Integer.parseInt(tcp[1], 16);
                if (port == 0) throw invalid();
                listeners
                    .computeIfAbsent(port, k -> new HashSet<>())
                    .add(tcp[2]);
            }
            String complete = fields(lines.get(cursor++), "PORTS", 2)[1];
            if (!Set.of("0", "1").contains(complete)) throw invalid();
            boolean known = complete.equals("1");
            Map<String, Integer> users = new HashMap<>();
            Map<String, String[]> packages = new LinkedHashMap<>();
            while (cursor < lines.size() - 1 &&
                lines.get(cursor).startsWith("PKG|")) {
                String[] pkg = fields(lines.get(cursor++), "PKG", 6);
                if (!NAME.matcher(pkg[1]).matches() ||
                    pkg[2].length() > 512 ||
                    pkg[3].isBlank() ||
                    pkg[3].length() > 128 ||
                    !Set.of("RUNNING", "STOPPED", "UNKNOWN").contains(pkg[4]) ||
                    !pkg[5].matches("[0-9]{0,10}") ||
                    packages.putIfAbsent(pkg[1], pkg) != null) throw invalid();
                users.merge(pkg[5], 1, Integer::sum);
            }
            DeviceResourcesDto resources =
                cursor == lines.size() - 1
                    ? null
                    : resources(fields(lines.get(cursor++), "RESOURCES", 6));
            if (cursor != lines.size() - 1) throw invalid();
            List<DevicePackageDto> inventory = new ArrayList<>();
            for (String[] pkg : packages.values()) {
                String uid = pkg[5];
                List<Integer> ports = null;
                if (known &&
                    !uid.isEmpty() &&
                    !"0".equals(uid) &&
                    users.get(uid) == 1) {
                    // 存在多个监听账号时不能把端口归给一项服务。
                    ports = listeners
                        .entrySet()
                        .stream()
                        .filter(entry ->
                                entry.getValue().size() == 1 &&
                                entry.getValue().contains(uid))
                        .map(Map.Entry::getKey)
                        .toList();
                }
                inventory.add(new DevicePackageDto(pkg[1],
                        pkg[2].isBlank() ? pkg[1] : pkg[2],
                        pkg[3],
                        pkg[4],
                        ports));
            }
            return new DeviceSnapshotDto(device.unique(),
                device.arch(),
                header[2],
                capacity,
                known ? List.copyOf(listeners.keySet()) : null,
                List.copyOf(inventory),
                "SSH",
                resources);
        } catch (NumberFormatException
            | ArithmeticException
            | IndexOutOfBoundsException e) {
            throw new DeviceException(DeviceErrorCode.SNAPSHOT, e);
        }
    }

    private static DeviceResourcesDto resources(String[] row) {
        Double cpu = decimal(row[1]);
        Long total = memoryBytes(row[2]);
        Long available = memoryBytes(row[3]);
        if (total != null && total == 0) total = null;
        if (total != null && available != null && available > total) available =
            null;
        return new DeviceResourcesDto(cpu != null && cpu > 100 ? null : cpu,
            total,
            available,
            decimal(row[4]),
            row[5].matches("[0-9]{1,12}") ? Long.parseLong(row[5]) : null);
    }

    private static Long memoryBytes(String kibibytes) {
        return kibibytes.matches("[0-9]{1,15}")
            ? Long.parseLong(kibibytes) * 1024
            : null;
    }

    private static Double decimal(String value) {
        return value.matches("[0-9]{1,9}(?:\\.[0-9]{1,6})?")
            ? Double.parseDouble(value)
            : null;
    }

    private static String[] fields(String line, String tag, int count) {
        String[] values = line.split("\\|", -1);
        if (values.length != count || !values[0].equals(tag)) throw invalid();
        return values;
    }

    private static DeviceException invalid() {
        return new DeviceException(DeviceErrorCode.SNAPSHOT);
    }
}
