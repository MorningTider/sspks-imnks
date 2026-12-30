package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=resource-test-password",
        "platform.upstream.workflow-runner.enabled=false",
    })
@AutoConfigureMockMvc
@Transactional
class TrackedResourceTest {

    private static final String REPO = "https://github.com/fixture/archive";
    private static final String SUFFIX = "-amd64.spk";
    private static final String PREFIX = "stable-";
    private static final Location TRACK = new Location(REPO,
        null,
        null,
        SUFFIX,
        null,
        null,
        null,
        true,
        PREFIX);

    @Resource
    private UpstreamResourceService service;

    @Resource
    private ObjectMapper json;

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate jdbc;

    @MockitoBean
    private ResourceReleaseProbe probe;

    private Location checked(int version) {
        return new Location(REPO,
            null,
            PREFIX + version + ".0.0",
            SUFFIX,
            null,
            String.valueOf(version).repeat(64),
            null,
            true,
            PREFIX,
            "archive",
            version + ".0-1");
    }

    private UpstreamResourceDto create() {
        when(probe.resolve(REPO, SUFFIX, PREFIX, null)).thenReturn(checked(1));
        return service.save(null, null, "Tracked", Type.RELEASE, TRACK);
    }

    private Step select(UpstreamResourceDto entry,
        boolean follow) throws Exception {
        Step input = json.readValue("""
            {"kind":"RESOURCE","value":"RELEASE","id":"get","settings":{"resource":{
            "id":"%s","revisionId":"%s","followLatest":%s}}}
            """.formatted(entry.id(), entry.revisionId(), follow),
            Step.class);
        return service.pin(input, null);
    }

    private UpstreamResourceDto latest() {
        return service.page(null, null, false, 1, 20).items().getFirst();
    }

    @Test
    void previewAndSaveRequireReselectingAnOutdatedPinBeforeOptingIn() throws Exception {
        String project = "a02b896c-440a-4566-889a-544ee40837a9";
        jdbc.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES(?, 'Release fixture', '', 'WORKSPACE', '', '')
            """,
            project);
        String url = "/api/admin/upstream/projects/" + project + "/workflow";
        UpstreamResourceDto first = create();
        String fixed = """
        {"scheduled":false,"steps":[{"kind":"RESOURCE","value":"RELEASE","id":"get","after":[],
        "settings":{"confirmed":true,"resource":{"id":"%s","revisionId":"%s","followLatest":false}}}]}
        """.formatted(first.id(), first.revisionId());
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(fixed))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.followLatest").value(false));
        when(probe.resolve(REPO, SUFFIX, PREFIX, checked(1))).thenReturn(checked(2));
        UpstreamResourceDto next = service.refresh(first.id(),
            first.revisionId());
        String follow = fixed.replace("\"followLatest\":false",
            "\"followLatest\":true");
        mvc.perform(post(url + "/resource-preview")
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(follow))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0030072"));
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(follow))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0030072"));
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(follow.replace(first.revisionId(), next.revisionId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.followLatest").value(true))
            .andExpect(jsonPath("$.data.steps[0].values.inputs[1].literal").value(checked(2).tag()));
    }

    @Test
    void hourlyCheckKeepsFixedBindingsAndFreezesTheLastGoodRevisionOnArchive() throws Exception {
        UpstreamResourceDto original = create();
        Step follow = select(original, true);
        Step fixed = select(original, false);
        when(probe.resolve(REPO, SUFFIX, PREFIX, checked(1))).thenReturn(checked(2));
        long first = original.updatedAt();
        service.checkDue(first + 3599000);
        assertEquals(1, latest().revision());
        service.checkDue(first + 3600001);
        UpstreamResourceDto next = latest();
        assertEquals(2, next.revision());
        assertEquals(checked(2), next.location());
        assertEquals(fixed, service.resolveFollowing(fixed));
        assertEquals(1, follow.settings().resource().revision());
        Step resolved = service.resolveFollowing(follow);
        assertEquals(next.revisionId(),
            resolved.settings().resource().revisionId());
        assertEquals(checked(2).sha256(),
            resolved.settings().resource().sha256());
        assertEquals("stable-2.0.0",
            resolved.values().inputs().get(1).literal().asText());
        service.archive(next.id(), next.revisionId());
        service.checkDue(first + 7200000);
        assertEquals(resolved, service.resolveFollowing(follow));
        assertTrue(service.page(null, null, false, 1, 20).items().isEmpty());
        assertThrows(UpstreamException.class, () -> select(original, true));
    }

    @Test
    void newTrackingRulesIgnoreUserProvidedDigestsAndDoNotReissueAnIdenticalRevision() throws Exception {
        when(probe.resolve(REPO, SUFFIX, PREFIX, null)).thenReturn(checked(1));
        when(probe.resolve(REPO, SUFFIX, PREFIX, checked(1))).thenReturn(checked(1));
        String request = """
        {"name":"Archive","type":"RELEASE","location":{"trackLatest":true,
         "repository":"https://github.com/fixture/archive","suffix":"-amd64.spk",
         "tagPrefix":"stable-","tag":"untrusted","sha256":"bogus","packageId":"other"}}
        """;
        mvc.perform(post("/api/admin/upstream/resources")
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.location.trackLatest").value(true))
            .andExpect(jsonPath("$.data.location.tag").value("stable-1.0.0"))
            .andExpect(jsonPath("$.data.location.sha256").value("1".repeat(64)))
            .andExpect(jsonPath("$.data.location.packageId").value("archive"));
        UpstreamResourceDto saved = latest();
        assertEquals(saved.revisionId(),
            service
                .save(saved.id(),
                    saved.revisionId(),
                    saved.name(),
                    Type.RELEASE,
                    TRACK)
                .revisionId());
        assertThrows(UpstreamException.class, () ->
            service.save(null,
                null,
                "Bad prefix",
                Type.RELEASE,
                new Location(REPO,
                    null,
                    null,
                    SUFFIX,
                    null,
                    null,
                    null,
                    true,
                    "*/")));
    }

    @Test
    void manualRefreshIsGuardedAndUnchangedAssetsDoNotDuplicateRevisions() throws Exception {
        UpstreamResourceDto original = create();
        String route =
            "/api/admin/upstream/resources/" + original.id() + "/refresh";
        when(probe.resolve(REPO, SUFFIX, PREFIX, checked(1))).thenReturn(checked(1),
            checked(2));
        mvc.perform(post(route)
                .with(csrf())
                .with(user("reader"))
                .param("revision", original.revisionId())).andExpect(status().isForbidden());
        for (int expected = 1; expected <= 2; expected++) {
            mvc.perform(post(route)
                    .with(csrf())
                    .with(user("admin").roles("ADMIN"))
                    .param("revision", original.revisionId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(expected))
                .andExpect(jsonPath("$.data.tracking.checkedAt").isNumber());
        }
        mvc.perform(post(route)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .param("revision", original.revisionId())).andExpect(status().isConflict());
        assertEquals(2, latest().revision());
    }

    @Test
    void failedProbeDoesNotAdvanceOrStopOtherResourcesAndCanRecover() {
        UpstreamResourceDto original = create();
        String alternate = "https://github.com/demo/toolkit";
        Location other = new Location(alternate,
            null,
            "v1.0.0",
            "-x64.spk",
            null,
            "a".repeat(64),
            null,
            true,
            "",
            "toolkit",
            "1.0-3");
        Location updated = new Location(alternate,
            null,
            "v2.0.0",
            "-x64.spk",
            null,
            "b".repeat(64),
            null,
            true,
            "",
            "toolkit",
            "2.0-1");
        when(probe.resolve(alternate, "-x64.spk", "", null)).thenReturn(other);
        service.save(null, null, "Toolkit", Type.RELEASE, other);
        when(probe.resolve(alternate, "-x64.spk", "", other)).thenReturn(updated);
        when(probe.resolve(REPO, SUFFIX, PREFIX, checked(1)))
            .thenThrow(new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY))
            .thenReturn(checked(1));
        service.checkDue(System.currentTimeMillis() + 3600001);
        UpstreamResourceDto failed = service
            .page("Tracked", null, false, 1, 20)
            .items()
            .getFirst();
        assertEquals(original.revisionId(), failed.revisionId());
        assertFalse(failed.tracking().error().isBlank());
        assertEquals(updated,
            service
                .page("Toolkit", null, false, 1, 20)
                .items()
                .getFirst()
                .location());
        assertNull(service
                .refresh(original.id(), original.revisionId())
                .tracking()
                .error());
        service.delete(original.id(), original.revisionId());
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_upstream_resource_checks WHERE revision_id=?",
                Integer.class,
                original.revisionId()));
    }

    @Test
    void cannotFollowStaticInputsOrSwitchAConsumerToAnUnrelatedSource() throws Exception {
        assertThrows(UpstreamException.class, () ->
            service.save(null, null, "Invalid", Type.DIRECT, TRACK));
        UpstreamResourceDto original = create();
        Step following = select(original, true);
        Location fixed = new Location(REPO,
            null,
            "stable-1.0.0",
            SUFFIX,
            null,
            "1".repeat(64),
            null);
        UpstreamResourceDto stopped = service.save(original.id(),
            original.revisionId(),
            "Manual",
            Type.RELEASE,
            fixed);
        assertNull(stopped.tracking());
        assertThrows(UpstreamException.class, () -> select(stopped, true));
        assertThrows(UpstreamException.class, () ->
            service.refresh(stopped.id(), stopped.revisionId()));
        when(probe.resolve(eq(REPO), anyString(), eq(PREFIX), isNull())).thenReturn(checked(3));
        service.save(stopped.id(),
            stopped.revisionId(),
            "New tracking series",
            Type.RELEASE,
            TRACK);
        assertEquals(original.revisionId(),
            service
                .resolveFollowing(following)
                .settings()
                .resource()
                .revisionId());
    }

    @Test
    void staleResponseCannotRecreateDeletedResource() {
        UpstreamResourceDto original = create();
        when(probe.resolve(eq(REPO), eq(SUFFIX), eq(PREFIX), any(Location.class))).thenAnswer(invocation -> {
            service.delete(original.id(), original.revisionId());
            return checked(2);
        });
        assertThrows(UpstreamException.class, () ->
            service.refresh(original.id(), original.revisionId()));
        assertTrue(service.page(null, null, false, 1, 20).items().isEmpty());
    }
}
