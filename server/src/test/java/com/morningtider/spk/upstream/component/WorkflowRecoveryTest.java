package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.platform.dto.AutomationSettings;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkflowRecoveryTest {

    private String reason(String state,
        String stage,
        boolean queued,
        int recoveries,
        long elapsed) {
        BuildTaskDo record = new BuildTaskDo();
        record.setState(state);
        record.setFailureStage(stage);
        return WorkflowRecovery.skipReason(BuildTaskDto.from(record),
            queued,
            recoveries,
            1000L,
            1000 + elapsed,
            AutomationSettings.defaults());
    }

    @Test
    void respectsTheIntervalAndTwoRetryBudget() {
        assertNotNull(reason("FAILED", "source-transient", false, 0, 299999));
        assertNull(reason("FAILED", "source-transient", false, 0, 300000));
        assertNull(reason("FAILED", "source-transient", false, 1, 300000));
        assertNotNull(reason("FAILED", "source-transient", false, 2, 300000));
        assertNull(reason("FAILED", "resource-exhausted", true, 1, 300001));
        assertNotNull(reason("FAILED", "resource-exhausted", true, 2, 300001));
        assertNull(reason("TIMED_OUT", null, true, 1, 300001));
        assertNotNull(reason("TIMED_OUT", null, false, 0, 300001));
    }

    @Test
    void retriesOnlyTransientPreparationFailuresWithinTheBudget() {
        for (String stage : List.of("docker-transient",
            "dependency-transient")) {
            assertNotNull(reason("FAILED", stage, false, 0, 299999));
            assertNull(reason("FAILED", stage, false, 0, 300000));
            assertNotNull(reason("FAILED", stage, false, 2, 300000));
            assertNotNull(reason("CANCELLED", stage, false, 0, 300000));
        }
    }

    @Test
    void neverReplaysUnclassifiedFailuresOrSideEffects() {
        for (String stage : List.of("fetch-source",
            "source-auth",
            "source-integrity",
            "source-archive",
            "dependency-integrity",
            "dependency-auth",
            "dependency-missing",
            "resource-exhausted",
            "docker-mount",
            "upload-spk",
            "upload-archive",
            "report-script",
            "custom-stage-1")) {
            assertNotNull(reason("FAILED", stage, false, 0, 310000));
        }
        assertNotNull(reason("CANCELLED", "source-transient", false, 0, 310000));
    }
}
