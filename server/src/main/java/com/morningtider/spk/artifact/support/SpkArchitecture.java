package com.morningtider.spk.artifact.support;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 根据套件声明判断支持的架构及同版本产物的适用范围。
 */
public final class SpkArchitecture {

    private static final Set<String> ARM = Set.of("armv8",
        "aarch64",
        "rtd1296",
        "rtd1619b");
    private static final Set<String> X86 = Set.of("x86_64",
        "geminilake",
        "x86",
        "apollolake",
        "avoton",
        "braswell",
        "broadwell",
        "broadwellnk",
        "broadwellnkv2",
        "broadwellntbap",
        "bromolow",
        "cedarview",
        "denverton",
        "epyc7002",
        "epyc7003",
        "epyc7003ntb",
        "geminilakenk",
        "grantley",
        "icelaked",
        "kvmx64",
        "purley",
        "r1000",
        "r1000nk",
        "v1000",
        "v1000nk");

    private SpkArchitecture() {}

    /** 判断声明是否可入库。 */
    public static boolean supported(String arch) {
        Set<String> values = tokens(arch);
        return (values.contains("noarch") ||
            values.contains("x86_64") ||
            values.contains("geminilake") ||
            values.stream().anyMatch(ARM::contains));
    }

    /** 判断套件是否支持指定目标。 */
    public static boolean accepts(String arch, String target) {
        Set<String> values = tokens(arch);
        return (values.contains("noarch") ||
            switch (target) {
                case "geminilake" -> values.contains("geminilake") ||
                    values.contains("x86_64");
                case "x86_64" -> values.contains("x86_64");
                case "armv8" -> values.contains("armv8") ||
                    values.contains("aarch64");
                default -> values.contains(target) ||
                    (ARM.contains(target) && values.contains("armv8"));
            });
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
        return (first.stream().anyMatch(second::contains) ||
            (first.contains("x86_64") &&
                second.stream().anyMatch(X86::contains)) ||
            (second.contains("x86_64") &&
                first.stream().anyMatch(X86::contains)) ||
            (first.stream().anyMatch(ARM::contains) &&
                second.stream().anyMatch(ARM::contains)));
    }

    /** 取 ARM 套件声明中的具体目标，用于审批构建配方。 */
    public static String armTarget(String arch) {
        return tokens(arch)
            .stream()
            .filter(ARM::contains)
            .sorted()
            .findFirst()
            .orElse(null);
    }

    private static Set<String> tokens(String arch) {
        return arch == null
            ? Set.of()
            : Arrays.stream(arch.toLowerCase(Locale.ROOT).strip().split("\\s+"))
                  .filter(token -> !token.isBlank())
                  .collect(Collectors.toSet());
    }
}
