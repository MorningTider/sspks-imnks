package com.morningtider.spk.diff.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.diff.dto.ArtifactDiffDto;
import com.morningtider.spk.diff.dto.ArtifactDiffDto.Change;
import com.morningtider.spk.diff.exception.DiffErrorCode;
import com.morningtider.spk.diff.exception.DiffException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpkDiffIndexTest {

    @TempDir
    Path directory;

    @Test
    void comparesBothPayloadFormatsAndShowsNoFileContent() throws Exception {
        Path original = DiffFixture.file(directory,
            "Service",
            false,
            "bin/worker");
        Path updated = DiffFixture.file(directory,
            "Service",
            true,
            "bin/worker");
        SpkDiffIndex before = SpkDiffIndex.read(original, "first");
        SpkDiffIndex after = SpkDiffIndex.read(updated, "second");
        ArtifactDiffDto diff = before.compareTo(after);
        assertEquals(diff,
            SpkDiffIndex.read(original, "first").compareTo(SpkDiffIndex.read(updated, "second")));
        assertTrue(before.compareTo(before).changes().isEmpty());
        assertEquals(List.of("dsmappname", "install_dep_packages", "version"),
            diff.changedInfoFields());
        assertEquals(List.of("Next"), diff.addedDependencies());
        assertEquals(List.of("Previous"), diff.removedDependencies());
        assertTrue(diff.dependencyNamesComplete());
        assertEquals("MENU", find(diff, "package.tgz/menu/config").group());
        assertEquals("PRIVILEGE", find(diff, "conf/privilege").group());
        assertEquals("DEPENDENCY", find(diff, "conf/PKG_DEPS").group());
        assertEquals("SCRIPT", find(diff, "scripts/preupgrade").group());
        assertNotEquals(find(diff, "scripts/preupgrade").before().sha256(),
            find(diff, "scripts/preupgrade").after().sha256());
        Change binary = find(diff, "package.tgz/bin/worker");
        assertEquals(binary.before().sha256(), binary.after().sha256());
        assertEquals("644", binary.before().mode());
        assertEquals("755", binary.after().mode());
        assertEquals(null, find(diff, "package.tgz/deleted").after());
        assertEquals(null, find(diff, "package.tgz/added").before());
        assertFalse(new ObjectMapper().writeValueAsString(diff).contains("secret-text"));
    }

    @Test
    void rejectsOtherPackagesAndInvalidOrDuplicatePaths() throws Exception {
        SpkDiffIndex base = SpkDiffIndex.read(DiffFixture.file(directory, "Service", false, "bin/worker"),
            "first");
        SpkDiffIndex other = SpkDiffIndex.read(DiffFixture.file(directory, "Other", false, "bin/worker"),
            "second");
        assertEquals(DiffErrorCode.BASE_INVALID.getCode(),
            assertThrows(DiffException.class, () ->
                base.compareTo(other)).getErrorCode());
        for (String name : List.of("../escape",
            "menu/config",
            "./menu/config",
            "dir/../file")) {
            Path invalid = DiffFixture.file(directory, "Service", false, name);
            assertThrows(DiffException.class, () ->
                SpkDiffIndex.read(invalid, "ignored"));
        }
    }

    @Test
    void countsTrailingBytesAndSkipsAgainstExpandedBudget() throws IOException {
        SpkDiffIndex.TarBudget limited = new SpkDiffIndex.TarBudget(new ByteArrayInputStream(new byte[128]),
            127);
        assertEquals(32, limited.skip(32));
        assertEquals(DiffErrorCode.LIMIT_EXCEEDED.getCode(),
            assertThrows(DiffException.class, limited::finish).getErrorCode());
        try (SpkDiffIndex.TarBudget exact = new SpkDiffIndex.TarBudget(new ByteArrayInputStream(new byte[127]),
                127)) {
            exact.finish();
        }
    }

    private Change find(ArtifactDiffDto diff, String path) {
        return diff
            .changes()
            .stream()
            .filter(change -> change.path().equals(path))
            .findFirst()
            .orElseThrow();
    }
}
