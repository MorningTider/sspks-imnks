package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import com.morningtider.spk.build.exception.BuildException;
import java.util.List;
import org.junit.jupiter.api.Test;

class BuildUpgradePolicyTest {

    @Test
    void readsOldPoliciesAndRestoresRulesWithNoManagedPaths() {
        BuildUpgradePolicyDto old = BuildUpgradePolicyDto.restore("folder\nfiles/*.db",
            null,
            null,
            null);
        assertNull(old.rules());
        assertEquals(List.of("folder", "files/*.db"), old.paths());

        String json = """
        {"scriptBackup":{"pointer":".last","pointerField":"copy.path","parent":"copies",
        "requiredEntries":["settings"],"optionalEntries":["extensions"]}}
        """;
        BuildUpgradePolicyDto policy = BuildUpgradePolicyDto.restore("",
            null,
            null,
            json);
        assertEquals(List.of(), policy.paths());
        assertEquals(policy,
            BuildUpgradePolicyDto.restore("", null, null, policy.rulesJson()));
    }

    @Test
    void persistsLifecycleForAnyRevisionWithoutRequiringBackups() {
        String json = """
        {"lifecycle":{"minimumFreeMiB":500,"minimumVersion":"1.0-3",
          "persistentPaths":["config","data/files"],"verifyStart":true,
          "verifyStop":true,"protectUninstall":true}}
        """;
        BuildUpgradePolicyDto policy = BuildUpgradePolicyDto.restore("",
            null,
            null,
            json);
        assertEquals(policy,
            BuildUpgradePolicyDto.restore("", null, null, policy.rulesJson()));
        assertEquals(List.of("config", "data/files"),
            policy.rules().lifecycle().persistentPaths());
        assertEquals(Boolean.TRUE,
            BuildUpgradePolicyDto.restore("data",
                null,
                null,
                "{\"lifecycle\":{\"allowRestore\":true}}")
                .rules()
                .lifecycle()
                .allowRestore());
    }

    @Test
    void limitsFailureRecoveryToOneExplicitDirectory() {
        String config = """
        {"lifecycle":{"verifyStart":true,"allowRestore":true,"restoreOnStartFailure":true}}
        """;
        BuildUpgradePolicyDto policy = BuildUpgradePolicyDto.restore("state",
            null,
            null,
            config);
        assertEquals(policy,
            BuildUpgradePolicyDto.restore("state",
                null,
                null,
                policy.rulesJson()));
        for (String paths : List.of("",
            "state\nconfig",
            "*.db",
            "nested/data")) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore(paths, null, null, config));
        }
        for (String rules : List.of(config.replace("true,", "false,"),
            config.replace("verifyStart", "verifyStop"),
            config.replace("allowRestore", "verifyStop"),
            config.replace("{\"lifecycle",
                "{\"optionalPaths\":[\"log\"],\"lifecycle"),
            config.replace("{\"lifecycle",
                "{\"scriptBackup\":{\"archive\":\"a.tar\",\"requiredEntries\":[\"cfg\"]},\"lifecycle"))) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore("state", null, null, rules));
        }
    }

    @Test
    void rejectsUnsafeDirectoriesAndIncompleteLifecycle() {
        for (String lifecycle : List.of("{}",
            "{\"minimumFreeMiB\":0}",
            "{\"minimumVersion\":\"beta\"}",
            "{\"persistentPaths\":[\"a/../b\"]}",
            "{\"persistentPaths\":[\"dir/*.db\"]}",
            "{\"persistentPaths\":[\"x\",\"x\"]}",
            "{\"verifyStart\":true,\"command\":\"invalid\"}",
            "{\"protectUninstall\":true}",
            "{\"allowRestore\":true}")) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore("",
                    null,
                    null,
                    "{\"lifecycle\":" + lifecycle + "}"));
        }
    }

    @Test
    void storesDatabaseRulesWithoutConnectionSecrets() {
        String rules = """
        {"database":{"engine":"POSTGRESQL","name":"demo","profile":"origin","restoreProfile":"isolated",
        "checks":[{"table":"records","minimumRows":1,"keyColumn":"id","keyValue":1,"valueColumn":"title"}]},
        "lifecycle":{"allowRestore":true}}
        """;
        String sqlite = rules.replace("\"POSTGRESQL\",\"name\":\"demo\",\"profile\":\"origin\",\"restoreProfile\":\"isolated\"",
            "\"SQLITE\",\"file\":\"data/live.db\"");
        for (String json : List.of(rules,
            rules.replace("POSTGRESQL", "MYSQL"),
            sqlite)) {
            BuildUpgradePolicyDto policy = BuildUpgradePolicyDto.restore("",
                null,
                null,
                json);
            assertEquals(policy,
                BuildUpgradePolicyDto.restore("",
                    null,
                    null,
                    policy.rulesJson()));
        }
        for (String path : List.of("data", "data/*.db", "data/live.db-wal")) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore(path, null, null, sqlite));
        }
        for (String invalid : List.of(rules.replace("isolated", "origin"),
            rules.replace("profile", "password"),
            rules.replace("demo", "postgres://user@host/db"),
            rules.replace("records", "records;"),
            rules.replace("allowRestore", "verifyStart"),
            rules.replace("\"keyValue\":1,", ""),
            rules.replace("\"minimumRows\":1", "\"minimumRows\":-1"),
            sqlite.replace("data/live.db", "../live.db"),
            sqlite.replace("\"allowRestore\":true",
                "\"allowRestore\":true,\"verifyStart\":true,\"restoreOnStartFailure\":true"))) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore("settings", null, null, invalid));
        }
    }

    @Test
    void rejectsUnknownOrUnsafeRules() {
        for (String rules : List.of("""
            {"checkPorts":[0]}
            """,
            """
            {"conflictPackages":["../other"]}
            """,
            """
            {"optionalPaths":["files"]}
            """,
            """
            {"healthStatuses":"204,300-200"}
            """,
            """
            {"scriptBackup":{"archive":"../user.tar","requiredEntries":["state"]}}
            """,
            """
            {"scriptBackup":{"pointer":"marker","parent":"..","requiredEntries":["state"]}}
            """,
            """
            {"scriptBackup":{"pointer":"marker","requiredEntries":["../data"]}}
            """,
            """
            {"unsupported":true}
            """)) {
            assertThrows(BuildException.class, () ->
                BuildUpgradePolicyDto.restore("files", 4000, "/", rules));
        }
    }
}
