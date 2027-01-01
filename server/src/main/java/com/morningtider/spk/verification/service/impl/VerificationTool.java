package com.morningtider.spk.verification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.build.support.BuildUpgradeEnvironment;
import com.morningtider.spk.verification.dto.VerificationDto.Check;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/**
 * 只执行平台分发的隔离工具。受检应用没有宿主机参数、路径或环境变量的控制权。
 */
@Component
class VerificationTool {

    private static final Set<String> ENVIRONMENT = Set.of("PATH",
        "HOME",
        "DOCKER_HOST",
        "SPK_UPGRADE_DATA_ROOT");
    private static final int MAX_BYTES = 256 * 1024;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private TrustedBindingService bindings;

    @Value("${platform.local-build.enabled:false}")
    private boolean localBuild;

    @Value("${platform.local-build.tools-directory}")
    private Path toolsDirectory;

    // 验收工具独立于构建执行器，授权正式验收无需同时允许在平台进程所在机器构建项目。
    @Value("${SPK_VERIFY_TOOLS:}")
    private String verifyTools = "";

    @Value("${SPK_VERIFY_PYTHON:}")
    private String verifyPython = "";

    @Value("${SPK_VERIFY_DOCKER_BIN:}")
    private String verifyDockerBin = "";

    @Value("${SPK_VERIFY_DOCKER_HOST:}")
    private String verifyDockerHost = "";

    // 独立 Worker 部署可以单独授权同名重发的隔离验收。路径仅来自部署配置。
    @Value("${SPK_REISSUE_VERIFY_TOOLS:}")
    private String reissueTools = "";

    @Value("${SPK_REISSUE_VERIFY_PYTHON:}")
    private String reissuePython = "";

    @Value("${SPK_REISSUE_DOCKER_BIN:}")
    private String reissueDockerBin = "";

    @Value("${SPK_REISSUE_DOCKER_HOST:}")
    private String reissueDockerHost = "";

    @Value("${platform.local-build.state-directory}")
    private Path stateDirectory;

    @Value("${platform.local-build.python}")
    private String python;

    @Value("${spring.datasource.url}")
    private String datasource;

    @Value("${platform.storage}")
    private Path storage;

    @Value("${SPK_ACCEPTANCE_CONFIG:}")
    private String configDirectory;

    /**
     * 将验收脚本与部署指定的解释器、容器运行环境作为一组选择，防止混用不同授权范围的参数。
     */
    private record Runner(Path directory,
        String interpreter,
        String dockerBin,
        String dockerHost) {
        boolean available() {
            return (directory.isAbsolute() &&
                Files.isRegularFile(directory.resolve("sspks_acceptance.py"),
                    LinkOption.NOFOLLOW_LINKS));
        }
    }

    private Runner runner() {
        if (!verifyTools.isBlank()) {
            return new Runner(Path.of(verifyTools),
                verifyPython.isBlank() ? python : verifyPython,
                verifyDockerBin,
                verifyDockerHost);
        }
        return new Runner(toolsDirectory.toAbsolutePath(), python, "", "");
    }

    boolean available() {
        return runner().available();
    }

    boolean externalOnly() {
        // 显式授权的工具损坏或被移除时必须报错，不能退回旧部署的未覆盖兼容路径。
        return verifyTools.isBlank() && !localBuild && !available();
    }

    void validate(JsonNode policy) {
        invoke(policy, null, false);
    }

    String policyFingerprint(JsonNode policy) {
        // 尚无受管规则时，快照以 JSON null 参与摘要，仍然绑定验收策略。
        try {
            return DigestUtils.sha256Hex(mapper.writeValueAsBytes(Arrays.asList(policy, bindings.snapshot())));
        } catch (JsonProcessingException error) {
            throw new VerificationException(VerificationErrorCode.POLICY,
                error);
        }
    }

    // 修订来自实际传给工具的快照，不能在报告落库时重新读取当前版本。
    record Execution(Findings report, ManagedAcceptance.Rule binding) {}

    Findings invoke(JsonNode policy, Target target, boolean preview) {
        Execution result = run(policy, target, preview);
        return result == null ? null : result.report();
    }

    Execution run(JsonNode policy, Target target, boolean preview) {
        return run(policy, target, preview, false);
    }

    Execution run(JsonNode policy,
        Target target,
        boolean preview,
        boolean reissue) {
        Runner runner = runner();
        if (reissue && externalOnly() && !reissueTools.isBlank()) {
            runner = new Runner(Path.of(reissueTools),
                reissuePython.isBlank() ? python : reissuePython,
                reissueDockerBin,
                reissueDockerHost);
        }
        if (!runner.available()) throw new VerificationException(VerificationErrorCode.TOOL);
        try {
            Path state = Files.createDirectories(stateDirectory.toAbsolutePath());
            Path work = Files.createTempDirectory(state, "verification-");
            try {
                return execute(work, policy, target, preview, runner);
            } finally {
                FileSystemUtils.deleteRecursively(work);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new VerificationException(VerificationErrorCode.TOOL,
                interrupted);
        } catch (IOException failure) {
            throw new VerificationException(VerificationErrorCode.TOOL,
                failure);
        }
    }

    private Execution execute(Path work,
        JsonNode policy,
        Target target,
        boolean preview,
        Runner runner) throws IOException, InterruptedException {
        Path directory = runner.directory();
        Path output = work.resolve("report.json");
        Path input = work.resolve("policy.json");
        mapper.writeValue(input.toFile(), policy);
        ProcessBuilder command = new ProcessBuilder(runner.interpreter(),
            "-B",
            directory.resolve("sspks_acceptance.py").toString());
        if (target == null) {
            command
                .command()
                .addAll(List.of("--validate-policy", input.toString()));
        } else {
            String digest = target.sha256().toLowerCase(Locale.ROOT);
            if (!digest.matches("[0-9a-f]{64}")) throw new VerificationException(VerificationErrorCode.ARTIFACT);
            command
                .command()
                .addAll(List.of("--artifact",
                        target.file().toAbsolutePath().toString(),
                        "--sha256",
                        digest,
                        "--policy",
                        input.toString(),
                        "--output",
                        output.toString()));
            if (preview) command.command().add("--preview");
        }
        Map<String, String> environment = command.environment();
        environment.keySet().retainAll(ENVIRONMENT);
        if (!runner.dockerHost().isBlank()) {
            if (!runner.dockerHost().startsWith("unix:///")) throw new VerificationException(VerificationErrorCode.TOOL);
            environment.put("DOCKER_HOST", runner.dockerHost());
        }
        if (!runner.dockerBin().isBlank()) {
            if (!Path.of(runner.dockerBin()).isAbsolute() ||
                runner.dockerBin().contains(java.io.File.pathSeparator)) throw new VerificationException(VerificationErrorCode.TOOL);
            environment.put("PATH",
                runner.dockerBin() +
                    java.io.File.pathSeparator +
                    environment.getOrDefault("PATH", "/usr/bin:/bin"));
        }
        BuildUpgradeEnvironment.configure(environment,
            storage,
            datasource,
            configDirectory);
        ManagedAcceptance approved =
            target == null ? null : bindings.snapshot();
        if (approved != null) {
            if (!Files.isRegularFile(directory.resolve("sspks/config/managed.py"),
                    LinkOption.NOFOLLOW_LINKS)) {
                throw new VerificationException(VerificationErrorCode.TOOL);
            }
            Path rules = work.resolve("approved-parameters.json");
            byte[] content = mapper.writeValueAsBytes(approved);
            Files.write(rules, content);
            environment.put("SPK_MANAGED_ACCEPTANCE_SHA256",
                DigestUtils.sha256Hex(content));
            environment.put("SPK_MANAGED_ACCEPTANCE",
                rules.toRealPath().toString());
        }
        environment.put("TMPDIR", work.toString());
        command
            .directory(work.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        Process helper = command.start();
        try {
            helper.getOutputStream().close();
            // 节点租约 20 分钟，预留静态分析、模型调用、清理和报告持久化的时间。
            if (!helper.waitFor(target == null ? 15 : preview ? 90 : 940,
                    TimeUnit.SECONDS)) {
                throw new VerificationException(VerificationErrorCode.TOOL);
            }
            if (target == null) {
                if (helper.exitValue() != 0) throw new VerificationException(VerificationErrorCode.POLICY);
                return null;
            }
            if (!Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS) ||
                Files.size(output) > MAX_BYTES) {
                throw new VerificationException(VerificationErrorCode.TOOL);
            }
            Findings report = mapper.readValue(output.toFile(), Findings.class);
            validateReport(report, target, policy, preview, helper.exitValue());
            ManagedAcceptance.Rule binding = forTarget(approved, target);
            if (approved != null &&
                !Objects.equals(binding, forTarget(bindings.snapshot(), target))) {
                throw new VerificationException(VerificationErrorCode.CHANGED);
            }
            if (binding != null &&
                !preview &&
                !"FAILED".equals(report.status()) &&
                report
                    .checks()
                    .stream()
                    .noneMatch(check ->
                            "extension".equals(check.id()) &&
                            "PASSED".equals(check.status()))) {
                throw new VerificationException(VerificationErrorCode.REPORT);
            }
            return new Execution(report, binding);
        } finally {
            if (helper.isAlive()) terminate(helper);
        }
    }

    private ManagedAcceptance.Rule forTarget(ManagedAcceptance snapshot,
        Target target) {
        if (snapshot == null) return null;
        return snapshot
            .rules()
            .stream()
            .filter(r -> r.packageId().equals(target.packageId()))
            .findFirst()
            .orElse(null);
    }

    private void validateReport(Findings report,
        Target target,
        JsonNode policy,
        boolean preview,
        int exit) {
        if (report == null ||
            report.schemaVersion() != 1 ||
            !target.sha256().equalsIgnoreCase(report.sha256()) ||
            !target.packageId().equals(report.packageId()) ||
            !target.version().equals(report.version()) ||
            report.fingerprint() == null ||
            !report.fingerprint().matches("[0-9a-f]{64}") ||
            report.scope() == null ||
            report.status() == null ||
            !Set.of("CROSS", "REPLAY", "STATIC").contains(report.scope()) ||
            report.checks() == null ||
            report.capabilities() == null ||
            report.evidence() == null ||
            report.diagnostics() == null ||
            report.plan() == null ||
            !report.plan().isObject() ||
            report
                .checks()
                .stream()
                .anyMatch(check ->
                        check == null ||
                        check.status() == null ||
                        check.id() == null ||
                        !Set.of("PASSED",
                            "FAILED",
                            "UNCOVERED",
                            "SKIPPED").contains(check.status()))) {
            throw new VerificationException(VerificationErrorCode.TOOL);
        }
        boolean accepted = switch (report.status()) {
            case "FAILED" -> exit == 2;
            case "PREVIEW" -> preview && exit == 0;
            case "PASSED", "UNCOVERED" -> {
                if (!satisfies(report, policy)) throw new VerificationException(VerificationErrorCode.REPORT);
                yield !preview && exit == 0;
            }
            default -> false;
        };
        if (!accepted) throw new VerificationException(VerificationErrorCode.TOOL);
    }

    // 工具输出与退出码均须符合已保存的要求，缺少验收证据时不得仅凭总状态放行。
    private boolean satisfies(Findings report, JsonNode policy) {
        Set<String> reported = new HashSet<>();
        Set<String> passed = new HashSet<>();
        for (Check check : report.checks()) {
            if (check.id().isBlank() || !reported.add(check.id())) return false;
            if ("PASSED".equals(check.status())) passed.add(check.id());
            else if (!"UNCOVERED".equals(check.status())) return false;
        }
        // 自动模式保留可选缺测项，必须与报告总状态一致。
        if ("PASSED".equals(report.status()) != reported.equals(passed)) return false;
        if (!passed.contains("archive")) return false;
        if (!scopeMatches(report, reported, passed)) return false;
        if (policy.path("requireBaseline").asBoolean() &&
            !"CROSS".equals(report.scope())) return false;
        for (JsonNode required : policy.path("required")) {
            if (!passed.contains(required.asText())) return false;
        }
        // 卸载只能在候选包全新安装并完成首次启停后验收，升级基线的安装记录不能代替。
        if (passed.contains("uninstall") && !passed.contains("install")) return false;
        if (("REQUIRED".equals(policy.path("mode").asText()) ||
                !policy.path("entrypoint").isEmpty()) &&
            !passed.contains("process")) return false;
        if (policy.has("port") && !passed.contains("tcp")) return false;
        if (policy.has("healthPath") && !passed.contains("http")) return false;
        if (!policy.path("dataPaths").isEmpty() && !passed.contains("files")) return false;
        if (!policy.path("sqlitePaths").isEmpty() && !passed.contains("sqlite")) return false;
        if (!policy.path("services").isEmpty() && !passed.contains("services")) return false;
        return (verifiedSteps(policy.path("checks"), passed) &&
            ("STATIC".equals(report.scope()) ||
                verifiedSteps(report.plan().path("checks"), passed)));
    }

    // 策略和自动发现的接口步骤都必须有逐项回执。
    private boolean verifiedSteps(JsonNode steps, Set<String> passed) {
        if (steps.isMissingNode()) return true;
        if (!steps.isArray() || (!steps.isEmpty() && !passed.contains("api"))) return false;
        for (JsonNode step : steps) {
            if (!passed.contains("api." + step.path("id").asText())) return false;
        }
        return true;
    }

    // 静态分析没有启动应用。同版重放不能填写旧版本，跨版演练须使用更低的 DSM 数字版本。
    private boolean scopeMatches(Findings report,
        Set<String> reported,
        Set<String> passed) {
        if ("STATIC".equals(report.scope())) {
            return (report.previousVersion() == null &&
                reported.contains("process") &&
                passed.equals(Set.of("archive")));
        }
        if (!passed.containsAll(Set.of("process", "upgrade", "restart")) ||
            !reported.contains("backup")) return false;
        if ("REPLAY".equals(report.scope())) return (report.previousVersion() == null);
        return (SpkVersion.isNumeric(report.previousVersion()) &&
            SpkVersion.isNumeric(report.version()) &&
            SpkVersion.compare(report.previousVersion(), report.version()) < 0);
    }

    private void terminate(Process helper) throws InterruptedException {
        List<ProcessHandle> children;
        try {
            children = helper.descendants().toList();
        } catch (RuntimeException unavailable) {
            // 部分沙箱禁用进程列表，仍需通知持有容器的工具进程执行清理。
            children = List.of();
        }
        // 先让平台工具处理 SIGTERM，回收临时容器。
        helper.destroy();
        try {
            helper.waitFor(20, TimeUnit.SECONDS);
        } finally {
            children
                .reversed()
                .stream()
                .filter(ProcessHandle::isAlive)
                .forEach(ProcessHandle::destroyForcibly);
            if (helper.isAlive()) {
                helper.destroyForcibly();
                helper.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
