package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 与 Worker 共用发行物内的只读受信目录，项目声明不能指定公共下载地址。 */
public final class ToolchainDefinitions {

    private static final Pattern MANAGED = Pattern.compile("custom:[a-z][a-z0-9_-]{0,24}:(long|short|version)");

    private ToolchainDefinitions() {}

    /** 目录中的证据文件组、工具范围、执行器和受信仓库。 */
    public record Definition(List<List<String>> markers,
        String repository,
        String primary,
        String executor,
        List<String> required,
        List<String> optional,
        List<String> tools,
        List<String> defaults) {}

    public static final Map<String, Definition> BUILTINS = load();
    public static final Set<String> TOOLS = BUILTINS.values()
        .stream()
        .flatMap(row -> row.tools().stream())
        .collect(Collectors.toUnmodifiableSet());

    private static Map<String, Definition> load() {
        try (InputStream input = ToolchainDefinitions.class.getResourceAsStream("/toolchains.json")) {
            LinkedHashMap<String, Definition> rows =
                new ObjectMapper().readValue(input, new TypeReference<>() {});
            return Collections.unmodifiableMap(rows);
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    /**
     * 判断是否为固定预设内的附加命令探测，探测参数只允许三种。
     *
     * @param template 模板标识
     * @return 是否使用平台登记的额外工具
     */
    public static boolean managed(String template) {
        return (template != null &&
            MANAGED.matcher(template).matches() &&
            !Set.of("sha256", "sha512", "native512").contains(template.split(":")[1]));
    }

    /**
     * 识别内置模板和已锁定的独立工具，不根据项目名推测环境。
     *
     * @param template 模板标识
     * @return 工具声明，未知模板返回空
     */
    public static Definition find(String template) {
        if (!managed(template)) return BUILTINS.get(template);
        String tool = template.split(":")[1];
        return new Definition(List.of(),
            null,
            tool,
            "shell",
            List.of(tool),
            List.of(),
            List.of(tool),
            List.of(tool));
    }

    /**
     * 按同目录文件名匹配，各组之间任选一组，组内必须全部存在。
     *
     * @param names 受限文件清单
     * @param markers 标记文件组
     * @return 是否命中
     */
    public static boolean matches(List<String> names,
        List<List<String>> markers) {
        return markers
            .stream()
            .anyMatch(group ->
                group
                    .stream()
                    .allMatch(pattern ->
                        pattern.startsWith("*.")
                            ? names
                                  .stream()
                                  .anyMatch(name ->
                                      name.endsWith(pattern.substring(1)))
                            : names.contains(pattern)));
    }
}
