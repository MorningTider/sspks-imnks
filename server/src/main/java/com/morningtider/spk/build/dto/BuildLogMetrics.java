package com.morningtider.spk.build.dto;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从本次构建预览提取 BuildKit 步骤计数和失败线索，不保存日志正文。
 *
 * @param hits 明确报告 CACHED 的步骤数
 * @param total 明确报告 CACHED 或 DONE 的步骤数
 * @param category 固定的诊断类别，未识别时为空
 */
public record BuildLogMetrics(int hits, int total, String category) {
    private static final Pattern STEP = Pattern.compile("(?m)^[ \\t]*#\\d+[ \\t]+(CACHED|DONE)(?=\\s|$)");

    /**
     * 仅对失败的任务给出诊断，避免把已恢复的重试记录算作失败。
     *
     * @param preview 解码后的阶段预览
     * @param failed 本次任务是否失败
     * @return 本次预览统计
     */
    public static BuildLogMetrics summarize(String preview, boolean failed) {
        return count(preview,
            failed ? diagnose(preview.toLowerCase(Locale.ROOT)) : null);
    }

    /**
     * 步骤计数覆盖整次构建，诊断只参考 Worker 失败阶段及该阶段的输出。
     *
     * @param detail 任务的日志预览，可能未上报
     * @param failed 本次任务是否失败
     * @param stage 失败阶段，旧执行端可为空
     * @return 步骤计数及诊断分类
     */
    public static BuildLogMetrics summarize(BuildAttemptLogDetailDto detail,
        boolean failed,
        String stage) {
        String preview = detail == null ? "" : detail.output();
        if (!failed || stage == null) return summarize(preview, failed);
        String category = switch (stage) {
            case "source-transient" -> "源码传输中断";
            case "source-auth" -> "源码授权失败";
            case "source-integrity" -> "源码校验失败";
            case "source-archive" -> "Git 归档失败";
            case "docker-transient" -> "Docker 连接或镜像传输中断";
            case "dependency-transient" -> "依赖传输中断";
            case "dependency-integrity" -> "依赖校验失败";
            case "dependency-auth" -> "依赖源授权或 TLS 校验失败";
            case "dependency-missing" -> "已授权依赖源未找到所需文件";
            case "docker-mount" -> "Docker 挂载失败";
            case "resource-exhausted" -> "构建资源不足";
            default -> {
                String output =
                    detail == null || detail.phaseOutputs().isEmpty()
                        ? preview
                        : detail.phaseOutputs().getOrDefault(stage, "");
                yield diagnose(output.toLowerCase(Locale.ROOT));
            }
        };
        return count(preview, category);
    }

    private static BuildLogMetrics count(String preview, String category) {
        Matcher steps = STEP.matcher(preview);
        int hits = 0;
        int total = 0;
        while (steps.find()) {
            total++;
            if ("CACHED".equals(steps.group(1))) hits++;
        }
        return new BuildLogMetrics(hits, total, category);
    }

    private static String diagnose(String text) {
        if (text.contains("bind source path does not exist") ||
            text.contains("mounts denied") ||
            text.contains("invalid mount config for type \"bind\"")) return "Docker 挂载失败";
        if ((text.contains("未知选项") && text.contains("mtime=")) ||
            (text.contains("unknown option") && text.contains("mtime")) ||
            (text.contains("unrecognized option") && text.contains("--mtime"))) return "Git 归档参数不受支持";
        if (text.contains("no matching distribution found for") ||
            text.contains("could not find a version that satisfies the requirement")) return "Python 依赖无匹配版本";
        if (text.contains("no space left on device") ||
            text.contains("disk quota exceeded")) return "磁盘不足";
        if (text.contains("out of memory") ||
            text.contains("oomkilled") ||
            text.contains("cannot allocate memory")) return "内存不足";
        if (text.contains("eintegrity") ||
            text.contains("checksum mismatch") ||
            text.contains("hash mismatch") ||
            text.contains("integrity check failed")) return "依赖校验失败";
        if (text.contains("authentication failed") ||
            text.contains("unauthorized") ||
            text.contains("could not read username")) return "认证失败";
        if (text.contains("eacces") || text.contains("permission denied")) return "权限不足";
        if (text.contains("eresolve") ||
            text.contains("resolutionimpossible") ||
            text.contains("incompatible dependencies") ||
            text.contains("frozen-lockfile is out of date")) return "依赖冲突";
        if (text.contains("too many requests") ||
            text.contains("rate limit exceeded")) return "请求限流";
        if (text.contains("timed out") ||
            text.contains("etimedout") ||
            text.contains("connection reset") ||
            text.contains("could not resolve host") ||
            text.contains("temporary failure in name resolution")) return "网络异常";
        return null;
    }
}
