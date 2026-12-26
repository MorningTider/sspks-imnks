package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Worker 在固定构建镜像内执行的独立任务。
 */
public record BuildScriptDto(String image,
    String workDirectory,
    String command,
    String runtime) {
    private static final Pattern NODE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:._-]{0,63}");

    /**
     * 检查包管理器脚本名称能否作为单个参数传给执行器。
     *
     * @param name 包管理器脚本名
     * @return 是否符合脚本名约束
     */
    public static boolean validNodeScriptName(String name) {
        return name != null && NODE_NAME.matcher(name).matches();
    }

    public BuildScriptDto {
        runtime = runtime == null ? "shell" : runtime;
    }

    public BuildScriptDto(String image, String workDirectory, String command) {
        this(image, workDirectory, command, "shell");
    }

    /** 校验镜像及源码工作目录，脚本通过既有 Worker 沙箱执行。 */
    public void validate() {
        if (image == null ||
            image.length() > 512 ||
            !image.matches("(?:[a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}") ||
            workDirectory == null ||
            workDirectory.length() > 160 ||
            !workDirectory.matches("[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*") ||
            Arrays.asList(workDirectory.split("/")).contains("..") ||
            command == null ||
            command.isBlank() ||
            command.length() > 16384 ||
            command.indexOf(0) >= 0 ||
            !Arrays.asList("shell", "python", "npm").contains(runtime)) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
    }

    /**
     * 生成兼容现有 Worker 协议的 Bash 入口。
     *
     * @return 沙箱中执行的 Bash 任务
     */
    public BuildScriptDto forWorker() {
        if ("shell".equals(runtime)) {
            return this;
        }
        if ("npm".equals(runtime)) {
            if (!validNodeScriptName(command)) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            return new BuildScriptDto(image,
                workDirectory,
                """
                name='%s'
                node -e '
                    const fs = require("node:fs");
                    const manifest = JSON.parse(fs.readFileSync("package.json", "utf8"));
                    const scripts = manifest.scripts ?? {};
                    const name = process.argv[1];
                    if (!Object.hasOwn(scripts, name) || typeof scripts[name] !== "string" || !scripts[name].trim()) {
                        console.error("No runnable script found in package.json: " + name);
                        process.exit(2);
                    }
                ' "$name"
                npm ci --offline
                exec npm run "$name"
                """.formatted(command));
        }
        String delimiter = "SPK_PYTHON_SOURCE";
        Set<String> lines = new HashSet<>(command.lines().toList());
        while (lines.contains(delimiter)) {
            delimiter += "_";
        }
        return new BuildScriptDto(image,
            workDirectory,
            "exec python3 - <<'" +
                delimiter +
                "'\n" +
                command +
                "\n" +
                delimiter +
                "\n");
    }
}
