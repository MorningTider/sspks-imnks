package com.morningtider.spk.artifact.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 根据套件声明判断支持的架构及同版本产物的适用范围。
 */
public final class SpkArchitecture {

    private record Families(Set<String> arm64, Set<String> amd64) {}

    private static final Families FAMILIES = loadFamilies();
    private static final Set<String> ARM = FAMILIES.arm64();
    private static final Set<String> X86 = FAMILIES.amd64();

    /** 与执行端共用发行包中的架构映射，未知或跨架构目标不能自动选择运行镜像。 */
    private static Families loadFamilies() {
        try (InputStream input = SpkArchitecture.class.getResourceAsStream("/architectures.json")) {
            Families families = new ObjectMapper().readValue(input,
                Families.class);
            if (!families.amd64().contains("x86_64") ||
                !families.arm64().contains("armv8") ||
                !Collections.disjoint(families.amd64(), families.arm64())) {
                throw new IllegalStateException("套件架构映射无效");
            }
            return families;
        } catch (IOException invalid) {
            throw new IllegalStateException("无法读取套件架构映射", invalid);
        }
    }

    private SpkArchitecture() {}

    /** 判断声明是否可入库。 */
    public static boolean supported(String arch) {
        Set<String> values = tokens(arch);
        return (!values.isEmpty() &&
            values
                .stream()
                .allMatch(value -> "noarch".equals(value) || validTarget(value)));
    }

    /**
     * 接受 DSM 的芯片代号，不将未知芯片推断为某个 CPU 家族。
     *
     * @param value 目标架构
     * @return 是否为有效的设备架构标识
     */
    public static boolean validTarget(String value) {
        return (value != null &&
            value.matches("[a-z0-9][a-z0-9_]{0,39}") &&
            !value.equals("noarch") &&
            !value.startsWith("mips"));
    }

    /** 判断套件是否支持指定目标。 */
    public static boolean accepts(String arch, String target) {
        Set<String> values = tokens(arch);
        return (values.contains("noarch") ||
            values.contains(target) ||
            (X86.contains(target) && values.contains("x86_64")) ||
            (("alpine".equals(target) || "alpine4k".equals(target)) &&
                values.contains("armv7")) ||
            ("628x".equals(target) && values.contains("armv5")) ||
            ("evansport".equals(target) && values.contains("i686")) ||
            (ARM.contains(target) &&
                (values.contains("armv8") ||
                    values.contains("arm64") ||
                    values.contains("aarch64"))));
    }

    /**
     * 从单一 CPU 家族的 DSM 架构集合推断构建平台。未知架构和混合声明不推断。
     *
     * @param arch 套件 INFO 或矩阵指定的架构
     * @return 容器目标平台，无法判定时为空
     */
    public static String buildPlatform(String arch) {
        Set<String> targets = tokens(arch);
        if (targets.equals(Set.of("noarch"))) return "linux/amd64";
        if (targets.isEmpty()) return null;
        if (ARM.containsAll(targets)) return "linux/arm64";
        if (X86.containsAll(targets)) return "linux/amd64";
        return null;
    }

    /** 判断两个声明是否会覆盖相同的目标。 */
    public static boolean overlaps(String left, String right) {
        Set<String> first = tokens(left);
        Set<String> second = tokens(right);
        if (first.isEmpty() ||
            second.isEmpty() ||
            first.contains("noarch") ||
            second.contains("noarch")) {
            return true;
        }
        return (first.stream().anyMatch(target -> accepts(right, target)) ||
            second.stream().anyMatch(target -> accepts(left, target)));
    }

    private static Set<String> tokens(String arch) {
        return arch == null
            ? Set.of()
            : Arrays.stream(arch.toLowerCase(Locale.ROOT).strip().split("\\s+"))
                  .filter(token -> !token.isBlank())
                  .collect(Collectors.toSet());
    }
}
