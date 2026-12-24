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
