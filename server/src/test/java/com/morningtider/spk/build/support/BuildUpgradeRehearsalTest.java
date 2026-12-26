package com.morningtider.spk.build.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildUpgradeRehearsalTest {

    private static final String HELPER = "scripts/sspks-upgrade";
    private static final String SOURCE =
        "#!/usr/bin/env python3\n# 升级检查\n# SSPKS-ACCEPTANCE-V1 CLEANUP\n";
    // Python hashlib 按排序后的 UTF-8 清单独立计算，TAR 顺序与清单不同。
    private static final String RECEIPT =
        "# SSPKS-REHEARSAL-V1 c885e0cd12424e636e68ed9b8103ebc81a1d236465db17f98f1b8f2a05e2e043\n";

    @TempDir
    Path directory;

    @Test
    void checksFinalScriptsAndEffectivePackageVersion() throws IOException {
        BuildPipelineDo revision = revision("state", null, null);
        Map<String, String> scripts = new LinkedHashMap<>();
        String command = "#!/bin/sh\n\"$here/sspks-upgrade\" demo 1.0-2 1 ";
        scripts.put("scripts/start-stop-status", command + "check\n");
        scripts.put("scripts/preupgrade", command + "preupgrade\n");
        scripts.put("scripts/postupgrade", command + "postupgrade\n");
        scripts.put("scripts/sspks-original-start-stop-status",
            "#!/bin/sh\nexit 0\n");
        scripts.put(HELPER, SOURCE + RECEIPT);
        BuildUpgradeRehearsal.verify(archive(scripts, "1.0-2"), revision);
        reject(archive(scripts, "1.0-3"), revision);

        scripts.put("./scripts/postupgrade",
            scripts.get("scripts/postupgrade"));
        reject(archive(scripts, "1.0-2"), revision);
        scripts.remove("./scripts/postupgrade");
        scripts.put(HELPER, SOURCE);
        reject(archive(scripts, "1.0-2"), revision);
        scripts.put(HELPER, SOURCE + RECEIPT + RECEIPT);
        reject(archive(scripts, "1.0-2"), revision);
        scripts.put(HELPER, SOURCE.replace("升级检查", "改动") + RECEIPT);
        reject(archive(scripts, "1.0-2"), revision);
        scripts.put(HELPER, SOURCE + RECEIPT);
        scripts.put("scripts/sspks-original-start-stop-status",
            "#!/bin/sh\nexit 1\n");
        reject(archive(scripts, "1.0-2"), revision);
    }

    @Test
    void retainsLegacyChecksWhenThereIsNoCleanupOrRecovery() throws IOException {
        PreparedSpk old = archive(Map.of(HELPER, SOURCE), "1.0-2");
        BuildUpgradeRehearsal.verify(old, null);
        BuildUpgradeRehearsal.verify(old, revision(null, null, null));
        BuildUpgradeRehearsal.verify(old, revision("data", false, null));
        BuildUpgradeRehearsal.verify(old,
            revision("", true, "{\"checkPorts\":[9001]}"));
        reject(old,
            revision("",
                true,
                """
                {"scriptBackup":{"archive":"upgrade.tar","requiredEntries":["data"]}}
                """));
        reject(old,
            revision("",
                true,
                """
                {"database":{"engine":"SQLITE","file":"db.sqlite","checks":[{"table":"records"}]}}
                """));
    }

    @Test
    void verifiesRetainedRestorableSnapshotAndRejectsOmittedRestore() throws IOException {
        BuildPipelineDo revision = revision("custom/data",
            false,
            """
            {"lifecycle":{"persistentPaths":["custom/data"],"verifyStart":true,"verifyStop":true,"allowRestore":true}}
            """);
        String command = "#!/bin/sh\n\"$here/sspks-upgrade\" demo 1.0-2 0 ";
        Map<String, String> scripts = new TreeMap<>();
        scripts.put("scripts/start-stop-status", command + "check\n");
        scripts.put("scripts/preupgrade", command + "preupgrade\n");
        scripts.put("scripts/postupgrade", command + "postupgrade\n");
        scripts.put("scripts/sspks-restore", command + "restore \"$@\"\n");
        scripts.put(HELPER, SOURCE.replace("CLEANUP", "RETAIN"));
        BuildUpgradeRehearsal.verify(withReceipt(scripts), revision);
        scripts.put(HELPER, SOURCE);
        reject(withReceipt(scripts), revision);
        scripts.put(HELPER, SOURCE.replace("CLEANUP", "RETAIN"));
        scripts.remove("scripts/sspks-restore");
        reject(withReceipt(scripts), revision);
    }

    private PreparedSpk withReceipt(Map<String, String> scripts) throws IOException {
        Map<String, String> copy = new TreeMap<>(scripts);
        StringBuilder manifest = new StringBuilder();
        copy.forEach((name, body) ->
            manifest
                .append(name)
                .append(" ")
                .append(DigestUtils.sha256Hex(body))
                .append("\n"));
        copy.put(HELPER,
            copy.get(HELPER) +
                "# SSPKS-REHEARSAL-V1 " +
                DigestUtils.sha256Hex(manifest.toString()) +
                "\n");
        return archive(copy, "1.0-2");
    }

    private void reject(PreparedSpk spk, BuildPipelineDo revision) {
        ArtifactException failure = assertThrows(ArtifactException.class, () ->
            BuildUpgradeRehearsal.verify(spk, revision));
        assertEquals("0010050", failure.getErrorCode());
    }

    private BuildPipelineDo revision(String paths,
        Boolean cleanup,
        String rules) {
        return new BuildPipelineDo("revision",
            "project",
            "python",
            null,
            null,
            null,
            null,
            null,
            "admin",
            null,
            null,
            cleanup,
            paths,
            null,
            null,
            rules,
            null,
            1,
            null,
            null);
    }

    private PreparedSpk archive(Map<String, String> scripts,
        String version) throws IOException {
        Path file = directory.resolve("demo.spk");
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> script : scripts.entrySet()) {
                byte[] bytes = script
                    .getValue()
                    .getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry(script.getKey());
                entry.setMode(0755);
                entry.setSize(bytes.length);
                tar.putArchiveEntry(entry);
                tar.write(bytes);
                tar.closeArchiveEntry();
            }
        }
        return new PreparedSpk(file,
            Map.of("package", "demo", "version", version),
            null,
            null,
            Files.size(file));
    }
}
