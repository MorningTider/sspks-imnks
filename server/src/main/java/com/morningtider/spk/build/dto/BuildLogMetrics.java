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
        Matcher steps = STEP.matcher(preview);
        int hits = 0;
        int total = 0;
        while (steps.find()) {
            total++;
            if ("CACHED".equals(steps.group(1))) hits++;
        }
        return new BuildLogMetrics(hits,
            total,
            failed ? diagnose(preview.toLowerCase(Locale.ROOT)) : null);
    }

    private static String diagnose(String text) {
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
