package com.morningtider.spk.build.support;

import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * 在新构建入库前核对构建节点演练过的脚本，不执行制品内容，也不追溯检查历史包。
 */
public final class BuildUpgradeRehearsal {

    private static final int SCRIPT_LIMIT = 1024 * 1024;
    private static final String HELPER = "scripts/sspks-upgrade";
    private static final List<String> HOOKS = List.of("scripts/preupgrade",
        "scripts/postupgrade",
        "scripts/start-stop-status");
    private static final Pattern RECEIPT = Pattern.compile("\n# SSPKS-ACCEPTANCE-V1 CLEANUP\n(# SSPKS-REHEARSAL-V1 ([a-f0-9]{64})\n)\\z");

    private BuildUpgradeRehearsal() {}

    /**
     * 按任务的审批修订判断是否会自动清理副本。即使上传时缺少整个升级助手，也不能跳过检查。
     *
     * @param spk 通过基础归档和 INFO 检查的暂存包
     * @param revision 本次构建使用的修订，无平台组包修订时为空
     * @throws ArtifactException 缺少演练记录、脚本已变更或文件不可读
     */
    public static void verify(PreparedSpk spk, BuildPipelineDo revision) {
        if (revision == null ||
            revision.upgradePaths() == null ||
            Boolean.FALSE.equals(revision.cleanupAfterUpgrade())) {
            return;
        }
        BuildUpgradePolicyDto policy = BuildPipelineDto.from(revision,
            List.of()).upgradePolicy();
        BuildUpgradePolicyDto.Rules rules = policy.rules();
        if (policy.paths().isEmpty() &&
            (rules == null ||
                (rules.scriptBackup() == null && rules.database() == null))) {
            return;
        }
        String command =
            "\"$here/sspks-upgrade\" " +
            spk.info().get("package") +
            " " +
            spk.info().get("version") +
            " 1 ";
        try (TarArchiveInputStream tar = new TarArchiveInputStream(Files.newInputStream(spk.file()))) {
            verifyScripts(tar, command, rules);
        } catch (IOException cause) {
            throw new ArtifactException(ArtifactErrorCode.SPK_READ_FAILED,
                cause);
        }
    }

    private static void verifyScripts(TarArchiveInputStream tar,
        String command,
        BuildUpgradePolicyDto.Rules rules) throws IOException {
        // 与构建节点一致，按文件名的 Unicode 码点顺序生成清单，忽略 TAR 内条目顺序。
        Map<String, String> hashes = new TreeMap<>((left, right) ->
            Arrays.compareUnsigned(left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8)));
        String receipt = null;
        TarArchiveEntry entry;
        while ((entry = tar.getNextEntry()) != null) {
            String name = Path.of(entry.getName()).normalize().toString();
            if (!name.startsWith("scripts/")) continue;
            if (hashes.containsKey(name) ||
                !entry.isFile() ||
                (entry.getMode() & 0111) == 0 ||
                entry.getSize() <= 0 ||
                entry.getSize() > SCRIPT_LIMIT ||
                name.contains("\n") ||
                name.contains("\r")) {
                throw invalid();
            }
            byte[] bytes = tar.readNBytes((int) entry.getSize());
            if (bytes.length != entry.getSize()) throw invalid();
            if (HELPER.equals(name)) {
                // 按单字节定位末行，使摘要覆盖原始字节，包括清理标记及其换行。
                String body = new String(bytes, StandardCharsets.ISO_8859_1);
                Matcher marker = RECEIPT.matcher(body);
                if (!marker.find() ||
                    body.indexOf("\n# SSPKS-REHEARSAL-V1 ") !=
                        marker.start(1) - 1 ||
                    (rules != null &&
                        rules.database() != null &&
                        !body.contains("\n# SSPKS-DATABASE-V1\n"))) {
                    throw invalid();
                }
                receipt = marker.group(2);
                bytes = Arrays.copyOf(bytes, marker.start(1));
            } else if (HOOKS.contains(name)) {
                verifyHook(name,
                    new String(bytes, StandardCharsets.UTF_8),
                    command,
                    rules);
            }
            hashes.put(name, DigestUtils.sha256Hex(bytes));
        }
        if (receipt == null || !hashes.keySet().containsAll(HOOKS)) throw invalid();
        StringBuilder manifest = new StringBuilder();
        hashes.forEach((name, hash) ->
            manifest.append(name).append(' ').append(hash).append('\n'));
        if (!receipt.equals(DigestUtils.sha256Hex(manifest.toString()))) throw invalid();
    }

    private static void verifyHook(String name,
        String body,
        String command,
        BuildUpgradePolicyDto.Rules rules) {
        String action = name.substring("scripts/".length());
        if ("start-stop-status".equals(action)) {
            boolean restore =
                rules != null &&
                rules.lifecycle() != null &&
                Boolean.TRUE.equals(rules.lifecycle().restoreOnStartFailure());
            action = restore ? "guarded-start" : "check";
        }
        if (!body.contains(command + action) ||
            ("preupgrade".equals(action) &&
                rules != null &&
                rules.scriptBackup() != null &&
                !body.contains(command + "capture"))) {
            throw invalid();
        }
    }

    private static ArtifactException invalid() {
        return new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_REHEARSAL_INVALID);
    }
}
