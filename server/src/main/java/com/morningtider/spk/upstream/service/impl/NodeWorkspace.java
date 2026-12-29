package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 仅匹配固定提交里已读取的 npm 和 Yarn 工作区成员，不按清单内容访问文件系统。 */
final class NodeWorkspace {

    private static final String SUFFIX = "/package.json";

    private NodeWorkspace() {}

    /** 支持明确的目录和按层匹配的星号。无法静态确定成员范围时返回 null，交由维护者确认。 */
    static List<String> members(String prefix,
        JsonNode workspaces,
        Set<String> files) {
        JsonNode packages = workspaces.isObject()
            ? workspaces.path("packages")
            : workspaces;
        if (!packages.isArray() || packages.size() > 128) return null;
        List<String[]> paths = new ArrayList<>();
        for (JsonNode entry : packages) {
            if (!entry.isTextual() || entry.textValue().length() > 512) return null;
            String value = entry.textValue();
            if (value.startsWith("./")) value = value.substring(2);
            if (value.endsWith("/")) value = value.substring(0,
                value.length() - 1);
            String[] parts = value.split("/", -1);
            for (String part : parts) {
                if (part.isEmpty() ||
                    part.equals(".") ||
                    part.equals("..") ||
                    (!part.equals("*") && !part.matches("[A-Za-z0-9_.@+ -]+"))) return null;
            }
            paths.add(parts);
        }
        return files
            .stream()
            .filter(file ->
                    file.startsWith(prefix) &&
                    file.endsWith(SUFFIX) &&
                    file.length() > prefix.length() + SUFFIX.length())
            .filter(file -> {
                String[] directory = file
                    .substring(prefix.length(), file.length() - SUFFIX.length())
                    .split("/");
                return paths
                    .stream()
                    .anyMatch(pattern -> matches(pattern, directory));
            })
            .sorted()
            .toList();
    }

    private static boolean matches(String[] pattern, String[] directory) {
        if (pattern.length != directory.length) return false;
        for (int i = 0; i < pattern.length; i++) {
            if (pattern[i].equals("*") && !directory[i].startsWith(".")) continue;
            if (!pattern[i].equals(directory[i])) return false;
        }
        return true;
    }
}
