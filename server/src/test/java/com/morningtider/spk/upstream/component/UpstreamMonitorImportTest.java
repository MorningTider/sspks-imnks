package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 部署清单使用管理台的检测服务，不替换已有项目。 */
class UpstreamMonitorImportTest {

    private static final String PROJECT = """
    {"name":"Test","repository":"https://github.com/example/project","source":"LATEST_TAG","minute":10}
    """;

    private final UpstreamWorkflowService workflows = mock(UpstreamWorkflowService.class);
    private final UpstreamProjectService projects = mock(UpstreamProjectService.class);

    private void load(Path plan) throws IOException {
        UpstreamMonitorImport importer = new UpstreamMonitorImport();
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            ReflectionTestUtils.setField(importer,
                "mapper",
                new ObjectMapper());
            ReflectionTestUtils.setField(importer,
                "validator",
                factory.getValidator());
            ReflectionTestUtils.setField(importer, "workflows", workflows);
            ReflectionTestUtils.setField(importer, "projects", projects);
            importer.importOnce(plan);
        }
    }

    @Test
    void validatesBeforeRegisteringMonitors(@TempDir Path home) throws IOException {
        Path plan = home.resolve("initial-monitors.json");
        Files.writeString(plan,
            "[" + PROJECT + "," + PROJECT.replace("LATEST_TAG", "SCRIPT") + "]");
        assertThrows(UpstreamException.class, () -> load(plan));
        verifyNoInteractions(workflows, projects);
        assertTrue(Files.exists(plan));
    }

    @Test
    void consumesPlanWithoutReplacingExistingMonitors(@TempDir Path home) throws IOException {
        Path plan = home.resolve("initial-monitors.json");
        Files.writeString(plan, "[" + PROJECT + "," + PROJECT + "]");
        UpstreamProjectDto project = mock(UpstreamProjectDto.class);
        when(project.id()).thenReturn("test");
        when(workflows.monitor(any(), eq("system:deployment")))
            .thenReturn(project)
            .thenThrow(new UpstreamException(UpstreamErrorCode.MONITOR_EXISTS));
        when(projects.check("test")).thenThrow(new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE));
        load(plan);
        verify(projects).check("test");
        assertFalse(Files.exists(plan));
        assertTrue(Files.exists(home.resolve("initial-monitors.applied.json")));
    }
}
