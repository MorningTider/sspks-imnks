package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto.Lifecycle;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto.Rules;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.dto.PreflightDto.Check;
import com.morningtider.spk.preflight.dto.PreflightDto.Verdict;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 单次设备预检。按套件标识判断升级与首次安装，显示名不参与匹配。 */
final class PreflightChecks {

    private final List<Check> checks = new ArrayList<>();
    private final SpkArtifactDto artifact;
    private final Map<String, String> info;
    private final DeviceDto device;
    private final DeviceSnapshotDto snapshot;
    private final DevicePackageDto current;
    private final BuildUpgradePolicyDto policy;
    private final Rules rules;
    private final Lifecycle lifecycle;

    PreflightChecks(SpkArtifactDto artifact,
        Map<String, String> info,
        DeviceDto device,
        BuildUpgradePolicyDto policy) {
        this.artifact = artifact;
        this.info = info;
        this.device = device;
        snapshot = device.snapshot();
        current = snapshot == null ? null : installed(artifact.getPackageId());
        this.policy = policy;
        rules = policy == null ? null : policy.rules();
        lifecycle = rules == null ? null : rules.lifecycle();
    }

    private DevicePackageDto installed(String id) {
        return snapshot
            .packages()
            .stream()
            .filter(p -> p.packageId().equals(id))
            .findFirst()
            .orElse(null);
    }

    PreflightDto evaluate(String revision,
        boolean sourceKnown,
        List<Check> dependencies,
        Function<List<String>, Map<String, String>> probe) {
        boolean identity =
            artifact.getPackageId().equals(info.get("package")) &&
            artifact.getVersion().equals(info.get("version"));
        add("制品身份",
            artifact.getPackageId() + " " + artifact.getVersion(),
            info.get("package") + " " + info.get("version"),
            identity);
        if (!sourceKnown) unknown("组包修订",
            "可追溯",
            "缺少原始修订，无法确认升级规则");
        else checks.add(new Check("升级规则",
                "原始制品声明",
                policy == null ? "使用 SPK 声明" : "已读取组包修订",
                Verdict.PASS));
        if (!identity ||
            snapshot == null ||
            device.lastSyncAt() == null ||
            !"ONLINE".equals(device.status())) {
            unknown("设备状态", "本次同步成功", "未获得可用的新快照");
        } else {
            String mismatch = DsmCompatibility.mismatch(info,
                snapshot.dsmVersion(),
                DsmTarget.device(snapshot.model(), snapshot.architecture()));
            add("机型与系统",
                snapshot.model() + " · DSM " + snapshot.dsmVersion(),
                mismatch == null ? "兼容" : mismatch,
                mismatch == null);
            upgrade();
            capacity();
            ports();
            checks.addAll(dependencies);
            pathsAndConflicts(probe);
        }
        long now = System.currentTimeMillis();
        if (device.lastSyncAt() != null &&
            (now - device.lastSyncAt() > 300000 || now < device.lastSyncAt())) unknown("采集时间", "最近五分钟", "快照过期或时钟不一致");
        Verdict verdict = checks
            .stream()
            .map(Check::verdict)
            .max(Verdict::compareTo)
            .orElse(Verdict.UNKNOWN);
        return new PreflightDto(device.id(),
            artifact.getPackageId(),
            artifact.getVersion(),
            artifact.getSha256(),
            revision,
            now,
            device.lastSyncAt(),
            verdict,
            List.copyOf(checks));
    }

    private void upgrade() {
        if (current == null) {
            add("安装方式", "按套件 ID 匹配", "首次安装", true);
            return;
        }
        String minimum = lifecycle == null ? null : lifecycle.minimumVersion();
        String expected =
            (minimum == null ? "" : "≥ " + minimum + " 且 ") +
            "低于 " +
            artifact.getVersion();
        if (!PackageRequirements.numeric(current.version()) ||
            !PackageRequirements.numeric(artifact.getVersion())) {
            unknown("升级路径", expected, current.version());
            return;
        }
        add("升级路径",
            expected,
            current.version(),
            SpkVersion.compare(current.version(), artifact.getVersion()) < 0 &&
                (minimum == null ||
                    SpkVersion.compare(current.version(), minimum) >= 0));
    }

    private void capacity() {
        long size = artifact.getSizeBytes();
        if (lifecycle != null && lifecycle.minimumFreeMiB() != null) size =
            Math.max(size, 1048576L * lifecycle.minimumFreeMiB());
        if (info.containsKey("extractsize")) {
            try {
                long kib = Long.parseLong(info.get("extractsize"));
                if (kib < 0) throw new NumberFormatException();
                size = Math.max(size, Math.multiplyExact(kib, 1024L));
            } catch (NumberFormatException | ArithmeticException invalid) {
                unknown("解压空间", "有效的 extractsize", "声明无法解析");
            }
        }
        String expected = "至少 " + size + " 字节";
        if (snapshot.freeBytes() == null) unknown("可用空间",
            expected,
            "未采集到容量");
        else add("可用空间",
            expected,
            snapshot.freeBytes() + " 字节",
            snapshot.freeBytes() >= size);
    }

    private void ports() {
        Set<Integer> ports = new LinkedHashSet<>();
        if (rules != null && rules.checkPorts() != null) ports.addAll(rules.checkPorts());
        boolean dynamic =
            rules != null && Boolean.TRUE.equals(rules.usePackagePort());
        if (dynamic) {
            if (current != null &&
                current.ports() != null &&
                current.ports().size() == 1) {
                ports.add(current.ports().getFirst());
            } else {
                unknown("动态端口",
                    "套件实际服务端口",
                    "需在安装环境核实变量值");
            }
        } else if (policy != null && policy.healthPort() != null) ports.add(policy.healthPort());
        String admin = info.get("adminport");
        if (!dynamic && admin != null && !admin.isBlank()) {
            if (admin.matches("[0-9]{1,5}") &&
                Integer.parseInt(admin) > 0 &&
                Integer.parseInt(admin) <= 65535) ports.add(Integer.valueOf(admin));
            else unknown("管理端口", "有效端口", "adminport 无法解析");
        }
        for (int port : ports) {
            String item = "TCP " + port;
            String expected = "空闲或仅本套件占用";
            if (snapshot.ports() == null) {
                unknown(item, expected, "未采集到监听端口");
                continue;
            }
            if (!snapshot.ports().contains(port)) {
                add(item, expected, "空闲", true);
                continue;
            }
            List<String> owners = snapshot
                .packages()
                .stream()
                .filter(p -> p.ports() != null && p.ports().contains(port))
                .map(DevicePackageDto::packageId)
                .toList();
            if (owners.isEmpty()) unknown(item,
                expected,
                "正在监听，归属未确认");
            else add(item,
                expected,
                String.join("、", owners),
                owners.equals(List.of(artifact.getPackageId())) &&
                    current != null &&
                    "RUNNING".equals(current.status()));
        }
    }

    private void pathsAndConflicts(Function<List<String>, Map<String, String>> probe) {
        Set<String> paths = new LinkedHashSet<>();
        if (current != null && policy != null) {
            paths.addAll(policy.paths());
            if (lifecycle != null && lifecycle.persistentPaths() != null) paths.addAll(lifecycle.persistentPaths());
        }
        List<String> conflicts =
            rules == null || rules.conflictPackages() == null
                ? List.of()
                : rules
                      .conflictPackages()
                      .stream()
                      .filter(id -> installed(id) != null)
                      .toList();
        String marker = rules == null ? null : rules.migrationMarker();
        Set<String> literal = new LinkedHashSet<>(paths);
        literal.removeIf(path -> path.contains("*"));
        if (current != null && !conflicts.isEmpty() && marker != null) literal.add(marker);
        Map<String, String> result = Map.of();
        if (!literal.isEmpty() && literal.size() <= 64) {
            try {
                result = probe.apply(List.copyOf(literal));
            } catch (DeviceException failure) {
                if (!Set.of(DeviceErrorCode.FORBIDDEN.getCode(),
                        DeviceErrorCode.UNREACHABLE.getCode(),
                        DeviceErrorCode.TIMEOUT.getCode(),
                        DeviceErrorCode.SNAPSHOT.getCode()).contains(failure.getErrorCode())) throw failure;
                unknown("数据路径采集",
                    "读取本次升级需要的路径",
                    failure.getMessage());
            }
        }
        for (String path : paths) {
            boolean directoryRequired =
                lifecycle != null &&
                lifecycle.persistentPaths() != null &&
                lifecycle.persistentPaths().contains(path);
            String expected =
                path +
                (directoryRequired
                    ? " 是可读写的安全目录"
                    : " 存在、可读且路径安全");
            switch (result.getOrDefault(path, "UNKNOWN")) {
                case "DIRECTORY" -> add("数据路径", expected, "目录可读", true);
                case "READ_ONLY_DIRECTORY" -> add("数据路径",
                    expected,
                    "目录缺少写入权限",
                    !directoryRequired);
                case "FILE" -> {
                    add("数据路径",
                        expected,
                        directoryRequired ? "应为目录，实际为文件" : "文件可读",
                        !directoryRequired);
                }
                case "MISSING" -> add("数据路径", expected, "未找到", false);
                case "UNSAFE" -> add("数据路径",
                    expected,
                    "路径或权限不符合要求",
                    false);
                default -> unknown("数据路径",
                    expected,
                    path.contains("*")
                        ? "通配符需在升级脚本中检查"
                        : "无法确认路径或权限");
            }
        }
        if (rules != null && rules.conflictPackages() != null) {
            for (String id : rules.conflictPackages()) {
                if (!conflicts.contains(id)) add("冲突套件",
                    id + " 未安装",
                    "未安装",
                    true);
                else if (marker == null || current == null) add("冲突套件",
                    id + " 未安装",
                    "已安装",
                    false);
                else if ("FILE".equals(result.get(marker))) add("冲突套件",
                    id + " 已迁移",
                    "发现迁移标记",
                    true);
                else if ("MISSING".equals(result.get(marker))) add("冲突套件",
                    id + " 已迁移",
                    "缺少迁移标记",
                    false);
                else unknown("冲突套件", id + " 已迁移", "无法确认迁移标记");
            }
        }
    }

    private void add(String item,
        String expected,
        String actual,
        boolean pass) {
        checks.add(new Check(item,
                expected,
                actual,
                pass ? Verdict.PASS : Verdict.BLOCKED));
    }

    private void unknown(String item, String expected, String actual) {
        checks.add(new Check(item, expected, actual, Verdict.UNKNOWN));
    }
}
