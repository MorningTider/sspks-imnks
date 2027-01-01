package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * 内置源码验证修订、每次运行独立的元数据和成功回执约束。仅执行端持有已核准的实际镜像目录。
 */
final class AutoVerification {

    private static final String DISABLED = "#!/bin/sh\nexit 1\n";
    private static final List<String> COMPLETE = List.of("claimed",
        "fetch-source",
        "prepare-toolchain",
        "prepare-dependencies",
        "custom-stage-1",
        "assemble-spk",
        "validate-spk",
        "upload-spk",
        "attempt-succeeded");

    private AutoVerification() {}

    static boolean supports(String repository, String source) {
        return (BuildPipelineDto.supportsVerificationRepository(repository) &&
            ("BRANCH".equals(source) ||
                "TAG".equals(source) ||
                "DEFAULT_BRANCH".equals(source)));
    }

    static BuildPipelineDo revision(String projectId) {
        String id = UUID.randomUUID().toString();
        String info = info(id);
        return new BuildPipelineDo(id,
            projectId,
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE,
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE,
            ".",
            ".",
            info,
            DISABLED,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            BuildPipelineDto.AUTO_VERIFY,
            null,
            info);
    }

    static String info(String id) {
        return """
        package="trial%s"
        version="1.0.0-1"
        arch="x86_64"
        displayname="Isolated verification"
        maintainer="Worker"
        description="Isolated build verification"
        os_min_ver="7.2-64570"
        sspks_verification_only="yes"
        """.formatted(id.replace("-", ""));
    }

    static void verify(BuildTaskDo task,
        PreparedSpk prepared,
        List<BuildAttemptPhaseDto> phases,
        BuildAttemptLogDetailDto log,
        String image,
        String platform) {
        if (log == null ||
            image == null ||
            !task.getTargetPlatform().equals(platform) ||
            !"yes".equals(prepared.info().get("sspks_verification_only")) ||
            !COMPLETE.equals(phases.stream().map(BuildAttemptPhaseDto::stage).toList())) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_MISSING);
        }
        List<String> receipts = log
            .phaseOutputs()
            .getOrDefault("validate-spk", "")
            .lines()
            .filter(line -> line.startsWith("SPK_AUTO_VERIFY "))
            .toList();
        String expected =
            "SPK_AUTO_VERIFY " +
            task.getCommitSha() +
            " " +
            prepared.sha256() +
            " SPK-PROBE-";
        if (receipts.size() != 1 ||
            !receipts
                .getFirst()
                .matches(Pattern.quote(expected) + "[a-f0-9]{32}")) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_MISSING);
        }
        requireDisabledHooks(prepared.file());
    }

    // 已经通过基本归档校验。仍要逐个核对禁止安装、升级和启动的钩子，避免仅凭 INFO 标志放行。
    private static void requireDisabledHooks(Path file) {
        Set<String> required = new HashSet<>(Set.of("scripts/preinst",
                "scripts/preupgrade",
                "scripts/start-stop-status"));
        // 组包器会给其余 DSM 生命周期补齐空操作脚本。
        Set<String> defaults = new HashSet<>(Set.of("scripts/postinst",
                "scripts/preuninst",
                "scripts/postuninst",
                "scripts/postupgrade"));
        byte[] disabled = DISABLED.getBytes(StandardCharsets.US_ASCII);
        byte[] noop = "#!/bin/sh\nexit 0\n".getBytes(StandardCharsets.US_ASCII);
        try (TarArchiveInputStream tar = new TarArchiveInputStream(Files.newInputStream(file))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String name = Path.of(entry.getName()).normalize().toString();
                if (!name.startsWith("scripts/")) continue;
                byte[] expected = required.remove(name)
                    ? disabled
                    : defaults.remove(name)
                      ? noop
                      : null;
                if (expected == null ||
                    !entry.isFile() ||
                    entry.isLink() ||
                    entry.isSymbolicLink() ||
                    (entry.getMode() & 0111) == 0 ||
                    entry.getSize() != expected.length ||
                    !Arrays.equals(expected, tar.readNBytes(expected.length))) {
                    throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_MISSING);
                }
            }
            if (!required.isEmpty()) throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_MISSING);
        } catch (IOException failure) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_MISSING,
                failure);
        }
    }
}
