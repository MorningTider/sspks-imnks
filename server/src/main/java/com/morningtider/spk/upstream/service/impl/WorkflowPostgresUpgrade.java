package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.support.BuildUpgradeEnvironment;
import com.morningtider.spk.upstream.service.impl.WorkflowResources.VerifiedPackage;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/**
 * 对没有组包步骤的 PostgreSQL 18 成品包执行本机隔离验收，只向流水线返回固定结果。
 */
@Component
class WorkflowPostgresUpgrade {

    private static final Set<String> ENVIRONMENT = Set.of("PATH",
        "HOME",
        "DOCKER_HOST",
        "SPK_UPGRADE_DATA_ROOT");
    private static final String FAILURE =
        "PostgreSQL 18 升级验收未通过，已阻止发布。请检查本机验收工具、已发布安装包和隔离运行环境。";

    @Value("${platform.local-build.tools-directory}")
    private Path toolsDirectory;

    @Value("${platform.local-build.state-directory}")
    private Path stateDirectory;

    @Value("${platform.local-build.python}")
    private String python;

    @Value("${spring.datasource.url}")
    private String datasource;

    @Value("${platform.storage}")
    private Path storage;

    Slot verify(VerifiedPackage verified,
        Slot slot,
        String artifactId,
        String summary) {
        try {
            String detail = switch (run(verified)) {
                case "SSPKS_UPGRADE_CROSS" -> "PostgreSQL 18 跨版本升级、读写、重启和备份恢复验收通过。";
                case "SSPKS_UPGRADE_REPLAY" -> "PostgreSQL 18 同版重放、读写、重启和备份恢复通过。无同架构已发布旧版，未验证跨版本升级。";
                default -> null;
            };
            if (detail != null) {
                return slot.result("SUCCEEDED",
                    artifactId,
                    null,
                    summary + "。" + detail);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            // 工具异常可能携带本机路径及第三方输出，统一返回固定提示。
        }
        return slot.result("FAILED", null, slot.buildId(), FAILURE);
    }

    private String run(VerifiedPackage verified)
        throws IOException, InterruptedException
    {
        String digest = verified.sha256().toLowerCase(Locale.ROOT);
        if (!digest.matches("[0-9a-f]{64}")) {
            return "";
        }
        Path state = Files.createDirectories(stateDirectory.toAbsolutePath());
        Path work = Files.createTempDirectory(state, "postgres-upgrade-");
        try {
            Path output = work.resolve("result");
            ProcessBuilder command = new ProcessBuilder(python,
                "-B",
                toolsDirectory
                    .toAbsolutePath()
                    .resolve("sspks_upgrade_contract.py")
                    .toString(),
                "--verify-postgresql18",
                verified.file().toAbsolutePath().toString(),
                digest);
            Map<String, String> environment = command.environment();
            environment.keySet().retainAll(ENVIRONMENT);
            BuildUpgradeEnvironment.configure(environment, storage, datasource);
            environment.put("TMPDIR", work.toString());
            command
                .directory(work.toFile())
                .redirectOutput(output.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
            Process helper = command.start();
            try {
                helper.getOutputStream().close();
                // 节点租约为 20 分钟，给进程回收和状态持久化预留时间。
                if (!helper.waitFor(1020, TimeUnit.SECONDS) ||
                    helper.exitValue() != 0) {
                    return "";
                }
                return lastLine(output);
            } finally {
                if (helper.isAlive()) {
                    terminate(helper);
                }
            }
        } finally {
            FileSystemUtils.deleteRecursively(work);
        }
    }

    private String lastLine(Path output) throws IOException {
        // 协议标记为短 ASCII 行，不加载完整日志，也不把前面的诊断内容当作成功凭据。
        try (RandomAccessFile file = new RandomAccessFile(output.toFile(), "r")) {
            file.seek(Math.max(0, file.length() - 64));
            String last = "";
            String line;
            while ((line = file.readLine()) != null) {
                last = line;
            }
            return last;
        }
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
