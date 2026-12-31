package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/** 多分支非相邻构建和组包必须沿显式产物绑定成对改写。 */
class WorkflowBoundAdaptationTest {

    private static final String SHA = "a".repeat(40);
    private static final String FLOW = """
    [
      {"id":"source","kind":"RESOURCE","value":"GIT","after":[]},
      {"id":"other","kind":"BUILD_APPLICATION","value":"base","after":["source"]},
      {"id":"server","kind":"BUILD_APPLICATION","value":"base","after":["source"]},
      {"id":"notice","kind":"NOTIFY","after":["server"]},
      {"id":"ship","kind":"PACKAGE_SPK","value":"base","after":["server"],
       "values":{"inputs":[{"name":"application","type":"ARCHIVE","binding":{"stepId":"server","output":"archive"}}]}}
    ]
    """;
    private final WorkflowAdaptation adaptation = new WorkflowAdaptation();
    private final BuildPipelineMapper revisions = mock(BuildPipelineMapper.class);
    private final BuildPipelineService pipelines = mock(BuildPipelineService.class);
    private final UpstreamAnalysisService analysis = mock(UpstreamAnalysisService.class);
    private final WorkflowSnapshots snapshots = new WorkflowSnapshots();

    WorkflowBoundAdaptationTest() {
        ReflectionTestUtils.setField(snapshots, "mapper", new ObjectMapper());
        ReflectionTestUtils.setField(adaptation, "snapshots", snapshots);
        ReflectionTestUtils.setField(adaptation, "pipelines", pipelines);
        ReflectionTestUtils.setField(adaptation, "revisions", revisions);
        ReflectionTestUtils.setField(adaptation, "analysis", analysis);
    }

    private Container inspect(String name) {
        return ContainerAnalysis.inspect(Map.of("Dockerfile",
                "FROM python:3.12\nWORKDIR /app\nCMD [\"python3\",\"" +
                    name +
                    ".py\"]"),
            List.of("Dockerfile"),
            List.of(),
            new ArrayList<>()).getFirst();
    }

    private void fixtures(boolean truncated) {
        Container before = inspect("main");
        String command =
            "python3 -I /sspks-native.py Dockerfile " +
            before.digest() +
            " app main.py --runtime python --bundle-runtime --compatible " +
            before.compatibleDigest() +
            "\n# sspks-adapt=" +
            "b".repeat(40) +
            ":" +
            before.adaptationDigest();
        BuildPipelineDo base = new BuildPipelineDo("base",
            "project",
            "buildkit-shell",
            "image",
            ".",
            "sspks-native",
            "info",
            "./sspks-run",
            "approver",
            null,
            null,
            false,
            null,
            null,
            null,
            null,
            "app",
            14,
            null,
            "info");
        when(revisions.findRevision("project", "base")).thenReturn(base);
        when(revisions.findStages("base")).thenReturn(List.of(new BuildPipelineStageDto("Build",
                    "image",
                    ".",
                    command,
                    "sspks-native",
                    "buildkit-shell",
                    "app",
                    List.of(),
                    null)));
        when(analysis.preview("project", SHA, List.of())).thenReturn(new UpstreamAnalysisDto(SHA,
                List.of(),
                List.of(),
                List.of(),
                true,
                List.of("Dockerfile"),
                List.of(),
                false,
                List.of(inspect("serve")),
                false,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                truncated,
                0,
                List.of()));
    }

    @Test
    void rewritesOnlyBoundNodesAndPreservesEdges() {
        fixtures(false);
        BuildPipelineDto saved = mock(BuildPipelineDto.class);
        when(saved.id()).thenReturn("adapted");
        when(pipelines.create(eq("project"), any(BuildPipelineDto.class))).thenReturn(saved);
        when(pipelines.approve("project", "adapted", "auto:base")).thenReturn(saved);
        List<Step> updated = snapshots.readSteps(adaptation.adapt("project", SHA, FLOW));
        assertEquals("base", updated.get(1).value());
        assertEquals("adapted", updated.get(2).value());
        assertEquals("adapted", updated.get(4).value());
        assertEquals(snapshots.readSteps(FLOW).get(3), updated.get(3));
        assertEquals(snapshots
                .readSteps(FLOW)
                .get(4)
                .values()
                .inputs()
                .getFirst()
                .binding(),
            updated.get(4).values().inputs().getFirst().binding());
    }

    @Test
    void neverInfersBindingFromPositionsOrMatchingIds() {
        String wrong = FLOW.replace("\"output\":\"archive\"",
            "\"output\":\"elsewhere\"");
        assertEquals(wrong, adaptation.adapt("project", SHA, wrong));
        String separate = FLOW.replace("\"PACKAGE_SPK\",\"value\":\"base\"",
            "\"PACKAGE_SPK\",\"value\":\"external\"");
        assertEquals(separate, adaptation.adapt("project", SHA, separate));
        verifyNoInteractions(revisions, analysis, pipelines);
    }

    @Test
    void rejectsIncompleteAnalysisBeforeChangingAnyRevision() {
        fixtures(true);
        assertThrows(UpstreamException.class, () ->
            adaptation.adapt("project", SHA, FLOW));
        verifyNoInteractions(pipelines);
    }

    @Test
    void savePreviewWithInsertedNodesDoesNotFetchOrApprove() {
        fixtures(false);
        var preview = adaptation.coverage("project", snapshots.readSteps(FLOW));
        assertEquals(2, preview.size());
        assertEquals("UNBOUND", preview.getFirst().strategy());
        assertEquals("server", preview.getLast().stepId());
        assertEquals("CONTAINER", preview.getLast().strategy());
        assertEquals(List.of("ship"), preview.getLast().packages());
        verifyNoInteractions(analysis, pipelines);
    }

    @Test
    void scopedEntryOnlyAdaptsReachableBindingsAndPreservesClientLock() {
        fixtures(false);
        assertEquals(FLOW,
            adaptation.adapt("project", SHA, FLOW, Set.of("other")));
        verifyNoInteractions(analysis, pipelines);
        BuildPipelineStageDto first = revisions.findStages("base").getFirst();
        BuildPipelineStageDto locked = new BuildPipelineStageDto(first.name(),
            first.image(),
            first.workDirectory(),
            first.command(),
            first.artifactPath(),
            first.executor(),
            first.stepKey(),
            first.inputSteps(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "buildkit",
            "linux/amd64;buildctl=0.18.1");
        when(revisions.findStages("base")).thenReturn(List.of(locked));
        BuildPipelineDto saved = mock(BuildPipelineDto.class);
        when(saved.id()).thenReturn("adapted");
        when(pipelines.create(eq("project"), any(BuildPipelineDto.class))).thenReturn(saved);
        when(pipelines.approve("project", "adapted", "auto:base")).thenReturn(saved);
        var scoped = snapshots.readSteps(adaptation.adapt("project",
                SHA,
                FLOW,
                Set.of("server", "notice", "ship")));
        assertEquals("base", scoped.get(1).value());
        assertEquals("adapted", scoped.get(2).value());
        assertEquals("adapted", scoped.get(4).value());
        ArgumentCaptor<BuildPipelineDto> dto = ArgumentCaptor.forClass(BuildPipelineDto.class);
        verify(pipelines).create(eq("project"), dto.capture());
        BuildPipelineStageDto updated = dto.getValue().stages().getFirst();
        assertEquals(locked.autoToolchain(), updated.autoToolchain());
        assertEquals(locked.toolchainLock(), updated.toolchainLock());
        assertEquals(locked.image(), updated.image());
        verify(analysis).preview("project", SHA, List.of());
    }
}
