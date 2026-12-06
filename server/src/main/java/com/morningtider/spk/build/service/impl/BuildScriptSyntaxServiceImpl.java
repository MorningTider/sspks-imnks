package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.dto.BuildScriptSyntaxDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 使用固定命令解析 Bash 或 Python 源码，限制诊断输出和解析进程。
 */
@Service
public class BuildScriptSyntaxServiceImpl implements BuildScriptSyntaxService {

    private static final Pattern BASH_LINE = Pattern.compile("line (\\d+)(?::| )");
    private static final Pattern PYTHON_POSITION = Pattern.compile("(?m)^SPK_SYNTAX_ERROR (\\d+) (\\d+)$");
    private static final Pattern NODE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:._-]{0,63}");
    private static final String PARSE_PYTHON = """
    import sys
    try:
        compile(sys.stdin.buffer.read().decode("utf-8"), "<editor>", "exec")
    except SyntaxError as error:
        print("SPK_SYNTAX_ERROR", error.lineno or 1, error.offset or 1)
        sys.exit(2)
    """;
    private final Semaphore slots = new Semaphore(4);

    @Override
    public BuildScriptSyntaxDto check(String runtime, String code) {
        if (runtime == null ||
            code == null ||
            code.isBlank() ||
            code.length() > 16384 ||
            code.indexOf(0) >= 0) {
            return invalid(1, null, "请输入有效代码，最多 16,384 字符。");
        }
        return switch (runtime) {
            case "npm", "pnpm" -> NODE_NAME.matcher(code).matches()
                ? valid("脚本名格式正确，脚本是否存在由构建环境确认。")
                : invalid(1,
                      null,
                      "请输入 package.json 中的脚本名，例如 build 或 test:unit。");
            case "shell" -> parse(code, false);
            case "python" -> parse(code, true);
            default -> invalid(1, null, "请选择支持的脚本类型。");
        };
    }

    @Override
    public void requireValid(String runtime, String code) {
        if (!check(runtime, code).valid()) {
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_SYNTAX);
        }
    }

    private BuildScriptSyntaxDto parse(String code, boolean python) {
        if (!slots.tryAcquire()) {
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_VALIDATOR_UNAVAILABLE);
        }
        Path directory = null;
        Process process = null;
        try {
            directory = Files.createTempDirectory("spk-script-check-");
            Path input = Files.writeString(directory.resolve("source"), code);
            Path output = directory.resolve("result");
            List<String> command = python
                ? List.of("python3", "-I", "-S", "-c", PARSE_PYTHON)
                : List.of("/bin/bash", "--noprofile", "--norc", "-n");
            ProcessBuilder builder = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectInput(input.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile());
            String path = builder.environment().get("PATH");
            builder.environment().clear();
            if (path != null) {
                builder.environment().put("PATH", path);
            }
            builder.environment().put("LC_ALL", "C");
            process = builder.start();
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                throw new BuildException(BuildErrorCode.BUILD_SCRIPT_VALIDATOR_UNAVAILABLE);
            }
            String diagnostic = Files.readString(output,
                StandardCharsets.UTF_8).strip();
            if (process.exitValue() == 0 &&
                (python || !diagnostic.contains("here-document at line"))) {
                return valid(python ? "Python 语法检查通过。" : "Bash 语法检查通过。");
            }
            Matcher location = (python ? PYTHON_POSITION : BASH_LINE).matcher(diagnostic);
            if (location.find()) {
                return invalid(Integer.parseInt(location.group(1)),
                    python
                        ? Math.max(1, Integer.parseInt(location.group(2)))
                        : null,
                    python
                        ? "Python 语法错误，请检查标记位置及附近代码。"
                        : "Bash 语法错误，请检查标记行及前一行。");
            }
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_VALIDATOR_UNAVAILABLE);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_VALIDATOR_UNAVAILABLE,
                failure);
        } catch (IOException failure) {
            throw new BuildException(BuildErrorCode.BUILD_SCRIPT_VALIDATOR_UNAVAILABLE,
                failure);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (directory != null) {
                delete(directory.resolve("source"));
                delete(directory.resolve("result"));
                delete(directory);
            }
            slots.release();
        }
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 检查结果与临时文件清理相互独立。
        }
    }

    private BuildScriptSyntaxDto valid(String message) {
        return new BuildScriptSyntaxDto(true, null, null, message);
    }

    private BuildScriptSyntaxDto invalid(Integer line,
        Integer column,
        String message) {
        return new BuildScriptSyntaxDto(false, line, column, message);
    }
}
