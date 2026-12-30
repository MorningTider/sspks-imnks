package com.morningtider.spk.build.support;

import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto.ImageEvidence;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只从 Worker 准备阶段读取环境选择，独立核对执行阶段观测与任务提交时的授权。 */
public final class BuildEnvironmentEvidence {

    private static final String ID = "sha256:[0-9a-f]{64}";
    private static final Pattern SELECTION = Pattern.compile("Environment selection: ([1-9][0-9]?) (DIRECT|COMPOSED) (" +
            ID +
            ") (" +
            ID +
            "(?:," +
            ID +
            "){0,31})");

    private static final Pattern MISMATCH = Pattern.compile("Environment mismatch: ([1-9][0-9]?) ([a-z][a-z0-9_+.:\\-]{0,52}) (missing|[0-9.]{1,35}) (required|[0-9<>=.,|~^*xX +!-]{1,160})");

    private static final Pattern CATALOG = Pattern.compile("Environment catalog: (" + ID + ") (" + ID + ")");
    private static final Pattern DOCKERFILE = Pattern.compile("Dockerfile upgrade: ([1-9][0-9]?) ([a-z][a-z0-9_]*) ([0-9.]{1,35}) ([0-9.]{1,35}) (unpinned|" +
            ID +
            ") (" +
            ID +
            ")");

    private BuildEnvironmentEvidence() {}

    private static boolean directoryEvidence(BuildEnvironmentPlan plan,
        List<BuildPipelineStageDto> stages,
        String preparation,
        Set<String> permitted) {
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        boolean trial = catalog != null && catalog.trialBuild();
        boolean changed = false;
        boolean verified = false;
        boolean passed = false;
        for (String line : preparation.lines().toList()) {
            if (line.startsWith("Environment catalog:")) {
                Matcher match = CATALOG.matcher(line);
                if (!match.matches() ||
                    !trial ||
                    !catalog.autoResolve() ||
                    catalog
                        .resolved()
                        .stream()
                        .noneMatch(r ->
                            r.image().endsWith("@" + match.group(1)))) return false;
                permitted.add(match.group(2));
            } else if (line.startsWith("Dockerfile upgrade:")) {
                Matcher match = DOCKERFILE.matcher(line);
                if (!match.matches() || !trial || !catalog.adaptDockerfile()) return false;
                int index = Integer.parseInt(match.group(1)) - 1;
                if (index >= stages.size() ||
                    !"buildkit".equals(stages.get(index).autoToolchain()) ||
                    !plan.baseImage().equals(stages.get(index).image())) return false;
                if (catalog
                        .resolved()
                        .stream()
                        .noneMatch(r ->
                                r.tool().equals(match.group(2)) &&
                                r.version().equals(match.group(4)) &&
                                r.image().endsWith("@" + match.group(6)))) return false;
                changed = true;
            } else if (line.startsWith("Environment selection:")) {
                changed = true;
            } else if ("Environment trial: CHECKED".equals(line)) {
                if (verified) return false;
                verified = true;
            } else if ("Environment trial: PASSED".equals(line) ||
                "Environment trial: RECOVERED".equals(line)) {
                passed = true;
            } else if ("Environment trial: FAILED".equals(line)) {
                return false;
            }
        }
        return !trial || (verified && (!changed || passed));
    }

    /**
     * 按执行顺序逐步核对主机记录。组包以外的步骤同样可以切换镜像。
     *
     * @param plan 任务冻结的环境授权
     * @param stages 任务修订中按位置排序的阶段
     * @param key 组包步骤标识
     * @param detail 已校验阶段归属、镜像标识及平台的构建报告
     * @param actual 任务上报的组包镜像 ID
     * @param original 入队时的组包镜像引用
     * @return 每步都有一致的观测及切换授权，且组包镜像与任务报告一致
     */
    public static boolean permits(BuildEnvironmentPlan plan,
        List<BuildPipelineStageDto> stages,
        String key,
        BuildAttemptLogDetailDto detail,
        String actual,
        String original) {
        if (plan == null ||
            !plan.enabled() ||
            actual == null ||
            detail == null ||
            key == null ||
            detail.phaseImages().size() != stages.size()) return false;
        Map<Integer, Matcher> selections = new HashMap<>();
        String preparation = detail
            .phaseOutputs()
            .getOrDefault("prepare-toolchain", "");
        Set<String> permitted = new HashSet<>(plan.candidates());
        if (!directoryEvidence(plan, stages, preparation, permitted)) return false;
        for (String line : preparation
            .lines()
            .filter(value -> value.startsWith("Environment selection:"))
            .toList()) {
            Matcher match = SELECTION.matcher(line);
            if (!match.matches()) return false;
            int index = Integer.parseInt(match.group(1));
            if (index > stages.size() || selections.put(index, match) != null) return false;
        }
        boolean packaged = false;
        for (int index = 1; index <= stages.size(); index++) {
            BuildPipelineStageDto stage = stages.get(index - 1);
            ImageEvidence observed = detail
                .phaseImages()
                .get("custom-stage-" + index);
            if (observed == null) return false;
            String image = observed.actualImageId();
            Matcher selection = selections.get(index);
            if (selection != null) {
                if (!authorized(plan, stage, image, selection, permitted)) return false;
            } else if (stage.image().startsWith("sha256:") &&
                !stage.image().equals(image)) {
                // 注册表清单摘要与容器的配置 ID 含义不同，仅裸 ID 可直接比对。
                return false;
            }
            if (key.equals(stage.stepKey())) {
                if (packaged ||
                    !original.equals(stage.image()) ||
                    !actual.equals(image)) return false;
                packaged = true;
            }
        }
        return packaged;
    }

    private static boolean authorized(BuildEnvironmentPlan plan,
        BuildPipelineStageDto stage,
        String image,
        Matcher selection,
        Set<String> permitted) {
        if (!ToolchainCatalog.usesClientTools(stage) ||
            !plan.baseImage().equals(stage.image()) ||
            stage.image().equals(image) ||
            !selection.group(3).equals(image)) return false;
        List<String> sources = List.of(selection.group(4).split(","));
        if (!permitted.containsAll(sources) ||
            new HashSet<>(sources).size() != sources.size()) return false;
        return "DIRECT".equals(selection.group(2))
            ? image.equals(selection.group(4))
            : plan.generate() && !permitted.contains(image);
    }

    /** 只展示固定格式的环境诊断，不返回脚本输出或环境变量。 */
    public static List<String> events(String preparation,
        BuildAttemptLogDetailDto log) {
        String failed =
            log == null
                ? ""
                : log.phaseOutputs().getOrDefault("check-image", "");
        return (preparation + "\n" + failed)
            .lines()
            .map(BuildEnvironmentEvidence::describe)
            .filter(s -> !s.isEmpty())
            .distinct()
            .limit(64)
            .toList();
    }

    private static String describe(String line) {
        Matcher docker = DOCKERFILE.matcher(line);
        if (docker.matches()) return ("步骤 " +
            docker.group(1) +
            " 的 Dockerfile 副本改用 " +
            docker.group(2) +
            " " +
            docker.group(4) +
            "，原版本 " +
            docker.group(3));
        if (line.matches("Environment reuse: [1-9][0-9]? " + ID)) return "已复用并重新核验项目专属环境";
        if (line.startsWith("Environment trial: ") ||
            line.startsWith("Environment download: ")) return switch (line) {
            case "Environment trial: STARTED" -> "使用本次源码执行隔离试构建";
            case "Environment trial: PASSED" -> "项目试构建通过，沿用本次产物";
            case "Environment trial: FAILED" -> "项目试构建未通过，未交付产物";
            case "Environment trial: ROLLBACK" -> "正在重新核验并试用上次成功的环境";
            case "Environment trial: RECOVERED" -> "回退环境已通过项目构建";
            case "Environment trial: CACHE_UNAVAILABLE" -> "环境复用记录暂不可用";
            case "Environment download: TIMEOUT" -> "可信镜像下载超时";
            case "Environment download: REJECTED" -> "候选镜像下载或核验失败";
            case "Environment download: NO_MATCH" -> "目录没有符合要求的版本，请检查同步状态、工具与架构";
            default -> "";
        };
        Matcher match = SELECTION.matcher(line);
        if (match.matches()) return ("步骤 " +
            match.group(1) +
            ("DIRECT".equals(match.group(2))
                ? " 已通过试构建并切换到备用镜像 "
                : " 已通过试构建并使用专属镜像 ") +
            match.group(3));
        Matcher mismatch = MISMATCH.matcher(line);
        if (mismatch.matches()) {
            String observed = "missing".equals(mismatch.group(3))
                ? "未检测到"
                : "实测 " + mismatch.group(3);
            String expected = "required".equals(mismatch.group(4))
                ? ""
                : "，要求 " + mismatch.group(4);
            return ("步骤 " +
                mismatch.group(1) +
                " · " +
                mismatch.group(2) +
                " " +
                observed +
                expected);
        }
        if (line.startsWith("Environment recovery: verified existing backup ")) return "已复核镜像备份及各层摘要";
        if (line.startsWith("Environment recovery: backup rejected for ")) return "原镜像备份已损坏，请核对本次修复结果";
        if (line.startsWith("Environment recovery: downloaded verified candidate ")) return "已拉取并核对授权目录中的镜像";
        if (line.matches("Environment upgrade: [0-9]{1,2} [a-z][a-z0-9_]{0,24} [0-9.]{1,35} [0-9.]{1,35}")) {
            String[] fields = line.split(" ");
            return ("步骤 " +
                fields[2] +
                " · " +
                fields[3] +
                " 本次使用 " +
                fields[5] +
                "，原锁为 " +
                fields[4]);
        }
        if (line.startsWith("Environment recovery: restored ")) return "已按原始摘要恢复镜像";
        if (line.startsWith("Environment recovery: saved verified backup ")) return "已保存并校验镜像备份";
        if (line.startsWith("Environment recovery: skipped backup due to disk")) return "磁盘余量或备份额度不足，已跳过本次备份";
        if (line.startsWith("Environment recovery: backup unavailable") ||
            line.startsWith("Environment recovery: backup rejected")) return "未能保存有效备份，已继续使用通过核验的本地镜像";
        if (line.startsWith("Environment recovery: Pinned image ")) return "镜像恢复失败，请查看镜像检查日志";
        if (line.startsWith("Environment recovery: ")) return "已完成执行镜像恢复或备份检查，详情见准备日志";
        if (line.matches("Environment preflight: [1-9][0-9]? (OK|BLOCKED|RETRY|MISMATCH)")) {
            String[] parts = line.split(" ");
            return ("步骤 " +
                parts[2] +
                switch (parts[3]) {
                    case "OK" -> " 环境预检通过";
                    case "BLOCKED" -> " 环境预检失败，已停止构建";
                    case "RETRY" -> " 执行环境暂时不可用，正在重试预检";
                    default -> " 工具缺失或版本不匹配";
                });
        }
        return "";
    }
}
