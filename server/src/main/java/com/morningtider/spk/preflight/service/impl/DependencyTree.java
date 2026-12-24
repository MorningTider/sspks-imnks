package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.preflight.dto.PreflightDto.Check;
import com.morningtider.spk.preflight.dto.PreflightDto.Verdict;
import com.morningtider.spk.preflight.service.impl.PackageRequirements.Rule;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 设备快照上的有界依赖遍历。每个制品只验证一次，保留到达该制品的各条约束。 */
final class DependencyTree {

    private static final int MAX_EDGES = 128;
    private static final int MAX_FILES = 32;
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private final PackageStore store;
    private final DsmArtifactIndex index;
    private final DeviceSnapshotDto device;
    private final DsmTarget target;
    private final Map<String, DevicePackageDto> installed = new HashMap<>();
    private final List<Check> rows = new ArrayList<>();
    private final Set<String> stack = new LinkedHashSet<>();
    private final Set<String> expanded = new HashSet<>();
    private final Map<String, List<Rule>> constraints = new HashMap<>();
    private final Map<String, List<SpkArtifactDto>> available = new HashMap<>();
    private long remaining = MAX_BYTES;
    private long indexReadBudget = MAX_BYTES;
    private int edges;

    DependencyTree(PackageStore store,
        DsmArtifactIndex index,
        DeviceSnapshotDto device) {
        this.store = store;
        this.index = index;
        this.device = device;
        this.target = DsmTarget.device(device.model(), device.architecture());
        for (DevicePackageDto item : device.packages())
            installed.put(item.packageId(), item);
    }

    List<Check> inspect(Map<String, String> info, String ini) {
        visit(info.get("package"), info, ini);
        return rows;
    }

    private void visit(String id, Map<String, String> info, String ini) {
        stack.add(id);
        try {
            List<Rule> rules = PackageRequirements.parse(info,
                ini,
                device.dsmVersion());
            if (rules.isEmpty() && stack.size() == 1) rows.add(new Check("DSM 运行依赖",
                    "满足声明",
                    "无适用的套件依赖或冲突声明",
                    Verdict.PASS));
            for (Rule rule : rules) {
                if (++edges > MAX_EDGES) {
                    if (edges == MAX_EDGES + 1) unknown("依赖数量超过检查上限");
                    break;
                }
                inspectRule(rule);
            }
            for (String key : List.of("install_dep_services",
                "start_dep_services")) {
                if (!info.getOrDefault(key, "").isBlank()) unknown("需要核实 DSM 系统服务 " + key);
            }
        } catch (IllegalArgumentException invalid) {
            unknown("无法完整解析依赖声明");
        } finally {
            stack.remove(id);
        }
    }

    private void unknown(String reason) {
        rows.add(new Check(String.join(" → ", stack),
                "可核实的依赖关系",
                reason,
                Verdict.UNKNOWN));
    }

    private void inspectRule(Rule rule) {
        DevicePackageDto current = installed.get(rule.id());
        String path = String.join(" → ", stack) + " → " + rule.id();
        String requirement = rule.description();
        if (!rule.conflict() && stack.contains(rule.id())) {
            rows.add(new Check(path, requirement, "循环依赖", Verdict.BLOCKED));
            return;
        }
        boolean comparable =
            current == null ||
            (rule.operator() == null && rule.maximum() == null) ||
            PackageRequirements.numeric(current.version());
        if (!comparable) {
            rows.add(new Check(path,
                    requirement,
                    "无法比较已安装版本",
                    Verdict.UNKNOWN));
            return;
        }
        boolean matches = current != null && rule.matches(current.version());
        String actual =
            current == null ? "未安装" : "已安装 " + current.version();
        if (rule.conflict()) {
            rows.add(new Check(path,
                    requirement,
                    actual,
                    matches ? Verdict.BLOCKED : Verdict.PASS));
            return;
        }
        List<Rule> limits = constraints.computeIfAbsent(rule.id(), key ->
            new ArrayList<>());
        limits.add(rule);
        List<SpkArtifactDto> choices = available.computeIfAbsent(rule.id(),
            store::publishedVersions);
        if (choices.size() > 128) {
            rows.add(new Check(path,
                    requirement,
                    actual + "，候选版本超过检查上限",
                    matches ? Verdict.UNKNOWN : Verdict.BLOCKED));
            return;
        }
        String problem = choices.isEmpty()
            ? "平台无此依赖"
            : "平台无满足全部版本约束的制品";
        SpkArtifactDto chosen = null;
        try {
            for (SpkArtifactDto option : choices
                .stream()
                .filter(a -> PackageRequirements.numeric(a.getVersion()))
                .sorted(Comparator.comparing(SpkArtifactDto::getVersion,
                        SpkVersion::newestFirst).thenComparingInt(this::priority))
                .toList()) {
                if (matches && !option.getVersion().equals(current.version())) continue;
                if (!limits
                        .stream()
                        .allMatch(limit -> limit.matches(option.getVersion()))) continue;
                if (option.getSizeBytes() > indexReadBudget) {
                    rows.add(new Check(path,
                            requirement,
                            actual + "，候选文件超过读取上限",
                            matches ? Verdict.UNKNOWN : Verdict.BLOCKED));
                    return;
                }
                indexReadBudget -= option.getSizeBytes();
                Map<String, String> fields = index
                    .read(store.file(option.getId()), option.getSha256())
                    .info();
                String reason = DsmCompatibility.mismatch(fields,
                    device.dsmVersion(),
                    target);
                if (reason != null) {
                    problem = reason;
                    continue;
                }
                if (List.of("yes", "true", "1").contains(fields.getOrDefault("beta", "").toLowerCase(Locale.ROOT))) {
                    problem = "依赖仅有测试版本";
                    continue;
                }
                chosen = option;
                break;
            }
            if (chosen == null) {
                rows.add(new Check(path,
                        requirement,
                        actual +
                            "，" +
                            (matches
                                ? "缺少可核对的同版制品，无法展开下级依赖"
                                : problem),
                        matches ? Verdict.UNKNOWN : Verdict.BLOCKED));
                return;
            }
            rows.add(new Check(path,
                    requirement,
                    actual + "，平台匹配 " + chosen.getVersion(),
                    matches ? Verdict.PASS : Verdict.BLOCKED));
            if (!expanded.add(chosen.getId())) return;
            if (expanded.size() > MAX_FILES ||
                chosen.getSizeBytes() > remaining ||
                stack.size() >= 12) {
                rows.add(new Check(path,
                        requirement,
                        "超过依赖包数量、深度或读取上限",
                        Verdict.UNKNOWN));
                return;
            }
            remaining -= chosen.getSizeBytes();
            Path file = store.verifyFile(chosen.getId()).file();
            Map<String, String> actualInfo = SpkInspector.inspect(file);
            visit(rule.id(),
                actualInfo,
                SpkInspector.inspectDsmConfiguration(file).dependencies());
        } catch (IOException | ServiceException invalid) {
            rows.add(new Check(path,
                    requirement,
                    "无法核验平台依赖包",
                    matches ? Verdict.UNKNOWN : Verdict.BLOCKED));
        }
    }

    private int priority(SpkArtifactDto a) {
        List<String> architectures = Arrays.asList(a.getArch().split("\\s+"));
        if (target != null && architectures.contains(target.arch())) return 0;
        return architectures.contains("noarch") ? 2 : 1;
    }
}
