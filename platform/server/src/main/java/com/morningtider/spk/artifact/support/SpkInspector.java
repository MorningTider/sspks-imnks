package com.morningtider.spk.artifact.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * 普通 TAR 格式 SPK 检查器，不执行安装包内脚本。
 */
public final class SpkInspector {

    private static final Pattern FIELD = Pattern.compile(
        "^([A-Za-z][A-Za-z0-9_]*)\\s*=\\s*([\"'])(.*?)\\2\\s*$"
    );

    /**
     * 读取安装包声明并拒绝路径逃逸及不兼容架构。
     *
     * @param file 待检查的 SPK 文件路径
     * @return 从 INFO 读取并校验的套件元数据
     * @throws IOException 文件不可读或归档读取失败时抛出
     * @throws InvalidSpkException 安装包不符合格式或兼容要求时抛出
     */
    public static Map<String, String> inspect(Path file) throws IOException {
        Map<String, String> info = new LinkedHashMap<>();
        boolean payload = false;
        int entries = 0;
        try (
            TarArchiveInputStream tar = new TarArchiveInputStream(
                Files.newInputStream(file)
            )
        ) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                if (++entries > 10000) throw new InvalidSpkException(
                    "归档条目过多"
                );
                String name = entry.getName();
                Path path = Path.of(name).normalize();
                if (
                    path.isAbsolute() ||
                    path.startsWith("..") ||
                    entry.isSymbolicLink() ||
                    entry.isLink()
                ) throw new InvalidSpkException("归档包含不安全路径或链接");
                if (
                    path.toString().equals("package.tgz") &&
                    entry.isFile() &&
                    entry.getSize() > 0
                ) payload = true;
                if (path.toString().equals("INFO")) {
                    if (
                        !info.isEmpty() ||
                        !entry.isFile() ||
                        entry.getSize() > 65536
                    ) throw new InvalidSpkException("INFO 无效");
                    String content = new String(
                        tar.readNBytes((int) entry.getSize()),
                        StandardCharsets.UTF_8
                    );
                    for (String line : content.split("\\R")) {
                        Matcher matcher = FIELD.matcher(line.strip());
                        if (matcher.matches()) info.put(
                            matcher.group(1),
                            matcher.group(3)
                        );
                    }
                }
            }
        }
        for (String key : List.of("package", "version", "arch"))
            if (
                info.getOrDefault(key, "").isBlank()
            ) throw new InvalidSpkException("缺少 SPK 字段: " + key);
        if (
            !info.get("package").matches("[A-Za-z0-9_.-]{1,128}")
        ) throw new InvalidSpkException("包标识无效");
        if (
            !Arrays.stream(info.get("arch").split("\\s+")).anyMatch(
                Set.of("noarch", "x86_64", "geminilake")::contains
            )
        ) throw new InvalidSpkException("当前仅接受 DS920+ 兼容架构");
        if (!payload) throw new InvalidSpkException("缺少 package.tgz");
        return info;
    }
}
