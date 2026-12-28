package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.PlatformMonitorDto.Memory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只读采样，所有探针只访问固定路径。单项缺测不影响 JVM、磁盘及其余内存指标。 */
record PlatformMemory(Long total, Long used, Memory details) {
    static PlatformMemory read(Long total,
        Long free,
        Long swapTotal,
        Long swapFree,
        Long reserve) {
        if (total == null || total <= 0) return new PlatformMemory(null,
            null,
            null);
        Long used = difference(total, free);
        if (swapTotal != null && swapTotal < 0) swapTotal = null;
        Long swapUsed = difference(swapTotal, swapFree);
        String system = System.getProperty("os.name", "");
        if (system.startsWith("Mac")) {
            return new PlatformMemory(total,
                used,
                mac(total,
                    command("/usr/bin/vm_stat"),
                    command("/usr/sbin/sysctl",
                        "-n",
                        "kern.memorystatus_vm_pressure_level"),
                    swapUsed,
                    swapTotal,
                    reserve));
        }
        if (system.equals("Linux")) {
            String root = "/sys/fs/cgroup/";
            boolean v2 = Files.isRegularFile(Path.of(root + "cgroup.controllers"));
            Long limit = number(file(root + (v2 ? "memory.max" : "memory/memory.limit_in_bytes")));
            Long current = number(file(root +
                        (v2 ? "memory.current" : "memory/memory.usage_in_bytes")));
            return linux(total,
                free,
                file("/proc/meminfo"),
                file("/proc/pressure/memory"),
                limit,
                current,
                reserve);
        }
        return new PlatformMemory(total,
            used,
            new Memory(null,
                null,
                null,
                null,
                null,
                null,
                swapUsed,
                swapTotal,
                null));
    }

    private static Long difference(Long total, Long free) {
        return total != null && free != null && free >= 0 && free <= total
            ? total - free
            : null;
    }

    static Memory mac(long total,
        String stats,
        String pressure,
        Long swapUsed,
        Long swapTotal,
        Long reserve) {
        Long page = match(stats, "page size of ([0-9]+) bytes");
        Long free = pages(stats, "Pages free", page, total);
        Long inactive = pages(stats, "Pages inactive", page, total);
        Long speculative = pages(stats, "Pages speculative", page, total);
        // 与 Worker 一致，vm_stat 分列空闲、非活跃和推测页，文件页不能重复加回。
        Long available = null;
        if (free != null && inactive != null) {
            long sum =
                free + inactive + (speculative == null ? 0 : speculative);
            if (sum <= total) available = sum;
        }
        Integer level = switch (pressure.strip()) {
            case "1", "2", "4" -> Integer.valueOf(pressure.strip());
            default -> null;
        };
        return new Memory("MACOS",
            available,
            pages(stats, "File-backed pages", page, total),
            pages(stats, "Pages occupied by compressor", page, total),
            level,
            null,
            swapUsed,
            swapTotal,
            reserve);
    }

    private static Long pages(String text,
        String label,
        Long size,
        long total) {
        Long count = match(text, "(?m)^" + label + ":\\h+([0-9]+)\\.");
        return size != null &&
            size > 0 &&
            count != null &&
            count <= total / size
            ? count * size
            : null;
    }

    static PlatformMemory linux(long total,
        Long free,
        String stats,
        String psi,
        Long limit,
        Long current,
        Long reserve) {
        Long physical = kb(stats, "MemTotal");
        Long available = kb(stats, "MemAvailable");
        if (physical == null || available == null || available > physical) available = null;
        boolean bounded = limit != null && limit > 0 && limit <= total;
        if (bounded || physical == null || physical != total) {
            long quota = bounded ? limit : total;
            Long used =
                bounded && current != null
                    ? Long.valueOf(Math.min(current, quota))
                    : quota == total
                      ? difference(total, free)
                      : null;
            Long remaining = difference(quota, used);
            Long headroom =
                remaining == null || available == null
                    ? null
                    : Math.min(available, remaining);
            // 不能把宿主的缓存、交换区、压力或 Worker 预留量归到容器上。
            return new PlatformMemory(quota,
                used,
                new Memory("CGROUP",
                    headroom,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
        Long swapTotal = kb(stats, "SwapTotal");
        Long cache = kb(stats, "Cached");
        Matcher sample = Pattern.compile("(?m)^some avg10=([0-9]+(?:\\.[0-9]+)?)\\h").matcher(psi);
        Double stall = sample.find() ? Double.valueOf(sample.group(1)) : null;
        return new PlatformMemory(total,
            difference(total, free),
            new Memory("LINUX",
                available,
                cache != null && cache <= total ? cache : null,
                null,
                null,
                stall != null && stall <= 100 ? stall : null,
                difference(swapTotal, kb(stats, "SwapFree")),
                swapTotal,
                reserve));
    }

    private static Long kb(String stats, String key) {
        Long value = match(stats, "(?m)^" + key + ":\\h+([0-9]+)\\h+kB$");
        return value != null && value <= Long.MAX_VALUE / 1024
            ? value * 1024
            : null;
    }

    private static Long match(String value, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(value);
        return matcher.find() ? number(matcher.group(1)) : null;
    }

    private static Long number(String value) {
        String text = value.strip();
        if (!text.matches("[0-9]{1,19}")) return null;
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String file(String path) {
        try {
            return Files.readString(Path.of(path), StandardCharsets.US_ASCII);
        } catch (IOException | SecurityException ignored) {
            return "";
        }
    }

    private static String command(String... command) {
        try {
            Process process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
            try {
                if (!process.waitFor(500, TimeUnit.MILLISECONDS) ||
                    process.exitValue() != 0) return "";
                return new String(process.getInputStream().readNBytes(8192),
                    StandardCharsets.US_ASCII);
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (IOException | SecurityException ignored) {
            return "";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
}
