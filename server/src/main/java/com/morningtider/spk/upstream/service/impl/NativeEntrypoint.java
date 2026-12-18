package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.NativeLaunch;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 解析最终阶段的显式前台入口，不执行命令或将任意参数、环境值写入报告。 */
final class NativeEntrypoint {

    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern FILE = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*");
    private static final Set<String> FLAGS = Set.of("serve",
        "server",
        "--foreground",
        "--no-daemon");
    private String directory = ".";
    private String entry;
    private String command;
    private boolean unsupported;
    private final List<String> environment = new ArrayList<>();

    void instruction(String name, String value) {
        switch (name) {
            case "WORKDIR" -> {
                if (value.equals("/")) directory = ".";
                else if (value.startsWith("/") && safe(value.substring(1))) directory = value.substring(1);
                else unsupported = true;
            }
            case "ENTRYPOINT" -> entry = value;
            case "CMD" -> command = value;
            case "ENV" -> environment.addAll(List.of(value.split("[ \\t]+")));
            case "FROM" -> unsupported = true;
            case "VOLUME" -> {
                if (!value.matches("/[a-zA-Z0-9_./-]+|\\[\\s*\"/[a-zA-Z0-9_./-]+\"\\s*]")) unsupported = true;
            }
            case
                "SHELL",
                "ONBUILD",
                "HEALTHCHECK",
                "STOPSIGNAL" -> unsupported = true;
            default -> {
            }
        }
    }

    NativeLaunch derive(String image, Set<String> volumes, Set<String> ports) {
        if (unsupported ||
            image.isEmpty() ||
            volumes.size() > 1 ||
            (directory.equals(".") && !"scratch".equalsIgnoreCase(image))) return null;
        // shell 形式的 ENTRYPOINT 会忽略 CMD，不能按 argv 拼接。
        if (entry != null &&
            ((!entry.startsWith("[") &&
                (command != null || !entry.startsWith("exec "))) ||
                (command != null && !command.startsWith("[")))) return null;
        List<String> words = new ArrayList<>();
        if (!append(entry, words) || !append(command, words) || words.isEmpty()) return null;
        String program = words.removeFirst();
        if (program.equals("/usr/bin/env") && !words.isEmpty()) program =
            words.removeFirst();
        if (program.equals("sh") || program.equals("/bin/sh")) {
            if (words.size() != 2 ||
                !words.getFirst().equals("-c") ||
                !words.getLast().matches("exec [a-zA-Z0-9_./= -]+")) return null;
            // 仅识别无引号、无展开、无重定向的单条 exec，不执行 shell。
            words = new ArrayList<>(List.of(words.getLast().substring(5).trim().split(" +")));
            program = words.removeFirst();
        }
        String runtime = switch (program) {
            case "node" -> "node";
            case "python", "python3" -> "python";
            case "java" -> "java";
            default -> "elf";
        };
        List<String> env = new ArrayList<>();
        if (runtime.equals("python")) {
            while (!words.isEmpty() &&
                Set.of("-u", "-B", "-uB", "-Bu").contains(words.getFirst())) {
                String flags = words.removeFirst();
                if (flags.contains("u")) env.add("PYTHONUNBUFFERED=1");
                if (flags.contains("B")) env.add("PYTHONDONTWRITEBYTECODE=1");
            }
        }
        if (!runtime.equals("elf")) {
            if (runtime.equals("java") &&
                (words.isEmpty() || !words.removeFirst().equals("-jar"))) return null;
            if (words.isEmpty()) return null;
            program = words.removeFirst();
            boolean recognized = switch (runtime) {
                case "python" -> program.endsWith(".py");
                case "node" -> program.matches(".*[.](?:js|cjs|mjs)");
                default -> program.endsWith(".jar");
            };
            if (!recognized) return null;
        }
        String prefix = directory.equals(".") ? "/" : "/" + directory + "/";
        if (program.startsWith(prefix)) program = program.substring(prefix.length());
        else if (program.startsWith("./")) program = program.substring(2);
        else if (runtime.equals("elf")) return null;
        if (!safe(program) ||
            (runtime.equals("elf") &&
                program.matches("(?i).*\\.(?:sh|js|py|jar|rb|pl|php|exe)"))) return null;
        String volume = volumes.isEmpty() ? "" : volumes.iterator().next();
        if (!volume.isEmpty() && !safe(volume.substring(1))) return null;
        for (String assignment : environment) {
            if (assignment.startsWith("PORT=") &&
                ports.contains(assignment.substring(5)) &&
                assignment.matches("PORT=[0-9]{1,5}")) env.add("PORT");
            else if (!volume.isEmpty() && assignment.equals("DATA_DIR=" + volume)) env.add("DATA_DIR");
            else if (runtime.equals("node") &&
                assignment.equals("NODE_ENV=production")) env.add(assignment);
            else if (runtime.equals("python") &&
                (assignment.equals("PYTHONDONTWRITEBYTECODE=1") ||
                    assignment.equals("PYTHONUNBUFFERED=1"))) env.add(assignment);
            else return null;
        }
        if (env.contains("PORT") && ports.size() != 1) return null;
        List<String> args = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String token = words.get(i);
            if (FLAGS.contains(token)) {
                args.add(token);
                continue;
            }
            String[] pair = token.split("=", 2);
            String key = pair[0];
            String value =
                pair.length == 2
                    ? pair[1]
                    : ++i < words.size()
                      ? words.get(i)
                      : "";
            if (key.equals("--port") &&
                value.matches("[0-9]{1,5}") &&
                ports.contains(value)) {
                args.add(key + (pair.length == 2 ? "=" : " ") + value);
            } else if (key.equals("--host") &&
                (value.equals("0.0.0.0") || value.equals("127.0.0.1"))) {
                args.add(key + (pair.length == 2 ? "=" : " ") + value);
            } else if ((key.equals("--data-dir") || key.equals("--data")) &&
                !volume.isEmpty() &&
                value.equals(volume)) {
                args.add(key + (pair.length == 2 ? "=" : " ") + "@data");
            } else return null;
        }
        if (!volume.isEmpty() &&
            !env.contains("DATA_DIR") &&
            args.stream().noneMatch(s -> s.endsWith("@data"))) return null;
        return new NativeLaunch(directory,
            program,
            runtime,
            List.copyOf(args),
            env.stream().distinct().toList());
    }

    private static boolean safe(String value) {
        return value.length() <= 180 && FILE.matcher(value).matches();
    }

    private static boolean append(String text, List<String> words) {
        if (text == null) return true;
        if (text.length() > 2048) return false;
        if (!text.startsWith("[")) {
            if (!text.matches("[a-zA-Z0-9_./= -]+")) return false;
            String command = text.startsWith("exec ")
                ? text.substring(5).trim()
                : text;
            words.addAll(List.of(command.split(" +")));
            return words.size() <= 16;
        }
        try {
            JsonNode list = JSON.readTree(text);
            if (!list.isArray() || list.size() > 16 || list.isEmpty()) return false;
            for (JsonNode word : list) {
                if (!word.isTextual()) return false;
                words.add(word.textValue());
            }
            return true;
        } catch (JsonProcessingException invalid) {
            return false;
        }
    }
}
