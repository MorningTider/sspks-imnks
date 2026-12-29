package com.morningtider.spk.repository.support;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 正式源、历史回退和设备预览共用的候选选择规则。回退仅替换经确认目标的匹配集，
 * 下架对所有机型生效，其他机型独占的制品仍参与后续供源。
 */
public final class DsmSupplyPolicy {

    private DsmSupplyPolicy() {}

    /** 已核验的同一套件版本。 */
    public record Candidate(SpkArtifactDto artifact,
        DsmArtifactIndex.Entry index) {}

    /** 下架清单、切换后的候选及需逐个检查来源策略的同版本包。 */
    public record Rollback(List<Candidate> removed,
        List<Candidate> remaining,
        List<Candidate> checks) {}

    /**
     * 识别 SPK INFO 布尔值。
     *
     * @param info 套件声明
     * @param key 字段名
     * @return 字段是否开启
     */
    public static boolean enabled(Map<String, String> info, String key) {
        String value = info
            .getOrDefault(key, "")
            .strip()
            .toLowerCase(Locale.ROOT);
        return "yes".equals(value) || "true".equals(value) || "1".equals(value);
    }

    /**
     * 识别正式源可展示的稳定版本。
     *
     * @param info 套件声明
     * @param firmware DSM 版本
     * @param target 目标机型
     * @return 是否符合正式源条件
     */
    public static boolean compatible(Map<String, String> info,
        String firmware,
        DsmTarget target) {
        return (!enabled(info, "beta") &&
            DsmCompatibility.matches(info, firmware, target));
    }

    /**
     * 同版本优先芯片专用包，其次是架构族，最后是 noarch，同优先级沿用目录顺序。
     *
     * @param current 当前候选
     * @param candidate 下一候选
     * @param target 实际供源机型
     * @return 更应展示的制品
     */
    public static Candidate latest(Candidate current,
        Candidate candidate,
        DsmTarget target) {
        int order = SpkVersion.compare(candidate.artifact().getVersion(),
            current.artifact().getVersion());
        if (order == 0) {
            order = Integer.compare(priority(candidate, target),
                priority(current, target));
        }
        return order > 0 ? candidate : current;
    }

    private static int priority(Candidate candidate, DsmTarget target) {
        List<String> architectures = Arrays.asList(candidate.index().info().getOrDefault("arch", "").split("\\s+"));
        if (architectures.contains(target.arch())) return 2;
        return architectures.contains("noarch") ? 0 : 1;
    }

    /**
     * 筛选有资格恢复至公开目录的历史包。
     *
     * @param target 目标制品
     * @return 不合格原因，合格时为空
     */
    public static String ineligible(SpkArtifactDto target) {
        if (target.isPublicReleaseBlocked()) return "套件禁止公开发布";
        if (!List.of("APPROVED", "UNLISTED", "PUBLISHED").contains(target.getState())) {
            return "只允许回退至已批准、已下架或已发布的制品";
        }
        if (!SpkVersion.isNumeric(target.getVersion())) return "目标制品版本不符合 DSM 数字版本格式";
        return null;
    }

    /**
     * 按本次指定机型确定回退范围，已发布列表可同时包含其他机型的包。
     *
     * @param published 按创建时间和 ID 倒序排列的已发布数字版本
     * @param selected 已核验且适用于目标机型的目标
     * @param firmware 所选目标的固件
     * @param machine 所选机型和架构
     * @return 全局下架范围及切换后的完整目录
     */
    public static Rollback rollback(List<Candidate> published,
        Candidate selected,
        String firmware,
        DsmTarget machine) {
        List<Candidate> removed = new ArrayList<>();
        List<Candidate> remaining = new ArrayList<>();
        List<Candidate> checks = new ArrayList<>();
        remaining.add(selected);
        checks.add(selected);
        for (Candidate candidate : published) {
            if (selected.artifact().getId().equals(candidate.artifact().getId())) continue;
            if (compatible(candidate.index().info(), firmware, machine)) {
                int order = SpkVersion.compare(candidate.artifact().getVersion(),
                    selected.artifact().getVersion());
                if (order > 0) {
                    removed.add(candidate);
                    continue;
                }
                if (order == 0) checks.add(candidate);
            }
            remaining.add(candidate);
        }
        remaining.sort(Comparator.comparing((Candidate candidate) -> candidate.artifact().getCreatedAt(),
                Comparator.reverseOrder()).thenComparing(candidate -> candidate.artifact().getId(),
                Comparator.reverseOrder()));
        return new Rollback(removed, remaining, checks);
    }
}
