package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.service.impl.WorkflowResources.VerifiedPackage;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.service.VerificationService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 所有套件在通过静态校验后使用同一验收服务。
 */
class WorkflowVerificationTest {

    @TempDir
    Path root;

    private final Slot slot = new Slot("PENDING",
        null,
        null,
        null,
        1,
        0,
        null,
        List.of(),
        null,
        null,
        null);
    private VerifiedPackage verified;

    @Test
    void runsOnlyAfterCompatibilityAndGatesEveryPackage() throws IOException {
        verified = new VerifiedPackage(Files.createFile(root.resolve("test package.spk")),
            "ab".repeat(32));
        VerificationService service = mock(VerificationService.class);
        when(service.verify(eq("project"), eq("run"), any(Target.class))).thenReturn(report("PASSED"), report("FAILED"), report("UNCOVERED"));
        WorkflowExecution execution = new WorkflowExecution();
        WorkflowResources resources = mock(WorkflowResources.class);
        WorkflowSnapshots snapshots = mock(WorkflowSnapshots.class);
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setProjectId("project");
        run.setId("run");
        ReflectionTestUtils.setField(execution, "flowResources", resources);
        ReflectionTestUtils.setField(execution, "flowSnapshots", snapshots);
        ReflectionTestUtils.setField(execution, "verification", service);
        when(resources.packageFile(run, null, "artifact")).thenReturn(verified);
        when(snapshots.project(run.getProjectId())).thenReturn(mock(UpstreamProjectDto.class));
        Step step = mock(Step.class);
        when(step.id()).thenReturn("verify");
        when(step.kind()).thenReturn(Kind.VERIFY_SPK);
        when(step.targetArchitecture()).thenReturn("x86_64");
        when(step.value()).thenReturn("7.4-90080");
        Binding node = new Binding(step, "draft", "draft", Set.of("draft"));
        try (MockedStatic<SpkInspector> inspector = mockStatic(SpkInspector.class)) {
            inspector
                .when(() -> SpkInspector.inspectForStorage(verified.file()))

                .thenReturn(info("alpha", "armv8"),
                    info("alpha", "x86_64"),
                    info("beta", "x86_64"),
                    info("gamma", "x86_64"));
            assertEquals("FAILED", execute(execution, run, node).state());
            verifyNoInteractions(service);
            Slot success = execute(execution, run, node);
            assertEquals("SUCCEEDED", success.state());
            assertEquals("artifact", success.artifactId());
            Slot failure = execute(execution, run, node);
            assertEquals("FAILED", failure.state());
            assertNull(failure.artifactId());
            Slot skipped = execute(execution, run, node);
            assertTrue(skipped.message().contains("UNCOVERED"));
            assertEquals("SUCCEEDED", skipped.state());
            verify(service, times(3)).verify(eq("project"),
                eq("run"),
                any(Target.class));
            verify(service).verify("project",
                "run",
                new Target(verified.file(),
                    "artifact",
                    verified.sha256(),
                    "alpha",
                    "1.0-1"));
        }
    }

    private Report report(String status) {
        return new Report("id",
            "artifact",
            1,
            "run",
            status,
            status,
            null,
            "OFF",
            0);
    }

    private Slot execute(WorkflowExecution execution,
        UpstreamWorkflowRunDo run,
        Binding node) {
        Slot draft = slot.result("SUCCEEDED", "artifact", null, null);
        return ReflectionTestUtils.invokeMethod(execution,
            "executeStep",
            run,
            List.of(node),
            node,
            Map.of("draft", draft),
            slot);
    }

    private SpkInspector.PackageInfo info(String name, String arch) {
        return new SpkInspector.PackageInfo(new byte[0],
            Map.of("package",
                name,
                "version",
                "1.0-1",
                "arch",
                arch,
                "os_min_ver",
                "7.2-64570"));
    }
}
