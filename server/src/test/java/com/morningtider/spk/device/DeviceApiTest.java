package com.morningtider.spk.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DeviceCredentials;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInventoryDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.dto.DeviceResourcesDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 使用隔离 SQLite 和本地采集替身，覆盖管理员会话、设备身份、凭证及快照生命周期。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-device-test",
        "platform.repository-base-url=https://spk.example",
        "platform.upstream.check-cron=-",
        "SPK_DEVICE_MASTER_KEY=eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class DeviceApiTest {

    private static final String BASE = "/api/admin/devices";
    private static final String PIN = "SHA256:" + "A".repeat(43);
    private static final String TEST_SECRET = "credential-from-temporary-test";

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry settings) {
        settings.add("platform.upstream.workflow-runner.enabled", () -> false);
        settings.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + temp.resolve("devices.sqlite"));
        settings.add("platform.storage", () ->
            temp.resolve("artifacts").toString());
        settings.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            temp.resolve("dependencies").toString());
        settings.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            temp.resolve("images").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private DeviceMapper records;

    @Resource
    private DeviceCredentials credentials;

    @Resource
    private DeviceService service;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private FakeSsh ssh;

    private MockHttpSession session;
    private Cookie csrf;

    @Test
    void unsavedSourcePolicyRequiresAWorkflowBuild() throws Exception {
        mvc.perform(get("/api/admin/packages/source-policy").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.allowManualUpload").value(false))
            .andExpect(jsonPath("$.data.requireWorkflowBuild").value(true));
    }

    @BeforeEach
    void login() throws Exception {
        ssh.error = null;
        ssh.hook = () -> {};
        csrf = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("username", "admin")
                    .param("password", "local-device-test"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
    }

    private MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder request,
        JsonNode payload) {
        return request
            .session(session)
            .cookie(csrf)
            .header("X-XSRF-TOKEN", csrf.getValue())
            .contentType(MediaType.APPLICATION_JSON)
            .content(payload.toString());
    }

    private JsonNode success(MockHttpServletRequestBuilder request,
        JsonNode payload) throws Exception {
        String reply = mvc
            .perform(authenticated(request, payload))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(reply.contains(TEST_SECRET));
        assertFalse(reply.contains("ciphertext"));
        return json.readTree(reply).get("data");
    }

    private ObjectNode config(String host) {
        return json
            .createObjectNode()
            .put("name", "device")
            .put("host", host)
            .put("fallbackHost", "backup.example")
            .put("username", "readonly")
            .put("syncMinutes", 15);
    }

    private String create(String host) throws Exception {
        JsonNode d = success(post(BASE),
            config(host).put("secret", TEST_SECRET));
        assertEquals("PRODUCTION", d.get("environment").textValue());
        assertEquals("NEVER", d.get("status").textValue());
        assertTrue(d.get("credentialConfigured").asBoolean());
        return d.get("id").asText();
    }

    @Test
    void targetRequiresOneKnownFamilyAcrossEnabledSnapshots() throws Exception {
        assertNull(targetArchitecture());
        DeviceDo first = records.selectById(create("192.0.2.1"));
        assertNull(targetArchitecture());
        snapshot(first, "geminilake");
        assertEquals("x86_64", targetArchitecture());
        DeviceDo second = records.selectById(create("192.0.2.2"));
        assertNull(targetArchitecture());
        snapshot(second, "v1000");
        assertEquals("x86_64", targetArchitecture());
        snapshot(second, "rtd1619b");
        assertNull(targetArchitecture());
        snapshot(first, "aarch64");
        assertEquals("armv8", targetArchitecture());
        for (String invalid : List.of("unknown",
            "noarch",
            "x86_64 armv8",
            "armv7")) {
            snapshot(first, invalid);
            assertNull(targetArchitecture());
        }
        first.setEnabled(false);
        records.updateById(first);
        assertEquals("armv8", targetArchitecture());
        second.setError("offline");
        records.updateById(second);
        assertNull(targetArchitecture());
    }

    private void snapshot(DeviceDo row, String arch) {
        row.setLastSyncAt(System.currentTimeMillis());
        row.setSnapshotJson(json.createObjectNode().put("architecture", arch).toString());
        records.updateById(row);
    }

    private String targetArchitecture() throws Exception {
        String reply = mvc
            .perform(get("/api/admin/platform/settings/target").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.firmware").isString())
            .andExpect(jsonPath("$.data.model").isString())
            .andReturn()
            .getResponse()
            .getContentAsString();
        return json
            .readTree(reply)
            .get("data")
            .path("architecture")
            .textValue();
    }

    @Test
    void credentialsAreBoundToDeviceAndExplicitlyRotated() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(post(BASE).session(session)).andExpect(status().isForbidden());
        String first = create("192.0.2.1");
        String second = create("2001:db8::2");
        String endpoint = BASE + "/" + first;
        DeviceDo one = records.selectById(first);
        assertEquals(TEST_SECRET, credentials.decrypt(one));
        assertFalse(one.getCiphertext().contains(TEST_SECRET));
        DeviceDo other = records.selectById(second);
        assertNotEquals(one.getCiphertext(), other.getCiphertext());
        other.setCiphertext(one.getCiphertext());
        assertThrows(DeviceException.class, () -> credentials.decrypt(other));
        String list = mvc
            .perform(get(BASE).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(list.contains(TEST_SECRET));
        assertFalse(list.contains(one.getCiphertext()));
        ObjectNode update = config("new.example");
        success(put(endpoint), update);
        assertEquals(one.getCiphertext(),
            records.selectById(first).getCiphertext());
        mvc.perform(authenticated(put(endpoint),
                update.deepCopy().put("username", "other"))).andExpect(status().isBadRequest());
        success(put(endpoint), update.put("secret", "new-" + TEST_SECRET));
        assertEquals("new-" + TEST_SECRET,
            credentials.decrypt(records.selectById(first)));
        success(put(endpoint + "/trust"),
            json.createObjectNode().put("fingerprint", PIN));
        success(put(endpoint), update.put("secret", ""));
        assertNull(records.selectById(first).getCiphertext());
        assertNull(records.selectById(first).getFingerprint());
        success(delete(endpoint), json.createObjectNode());
        assertNull(records.selectById(first));
        assertEquals(1, service.list().size());
    }

    @Test
    void probeDoesNotTrustAndOfflineKeepsLastCompleteSnapshot() throws Exception {
        String id = create("first.example");
        String endpoint = BASE + "/" + id;
        ObjectNode empty = json.createObjectNode();
        assertFalse(success(post(endpoint + "/probe"), empty)
                .get("trusted")
                .asBoolean());
        assertTrue(records.due(System.currentTimeMillis()).isEmpty());
        mvc.perform(authenticated(post(endpoint + "/sync"), empty))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0100008"));
        mvc.perform(authenticated(put(endpoint + "/trust"),
                empty.deepCopy().put("fingerprint", "SHA256:" + "X".repeat(43)))).andExpect(status().isConflict());
        success(put(endpoint + "/trust"),
            empty.deepCopy().put("fingerprint", PIN));
        assertTrue(success(post(endpoint + "/probe"), empty)
                .get("trusted")
                .asBoolean());
        assertEquals(List.of(id), records.due(System.currentTimeMillis()));
        JsonNode live = success(post(endpoint + "/sync"), empty);
        assertEquals("ONLINE", live.get("status").asText());
        assertEquals("backup.example", live.get("connectedHost").asText());
        assertEquals("suite",
            live.at("/snapshot/packages/0/packageId").asText());
        assertTrue(records.due(live.get("lastAttemptAt").asLong() + 899999).isEmpty());
        assertEquals(List.of(id),
            records.due(live.get("lastAttemptAt").asLong() + 900000));
        ssh.error = DeviceErrorCode.AUTH;
        JsonNode stale = success(post(endpoint + "/sync"), empty);
        assertEquals("OFFLINE", stale.get("status").asText());
        assertEquals(live.get("lastSyncAt"), stale.get("lastSyncAt"));
        assertEquals(live.get("snapshot"), stale.get("snapshot"));
        assertEquals(DeviceErrorCode.AUTH.getMessage(),
            service.get(id).error());
        success(put(endpoint), config("first.example").put("enabled", false));
        assertEquals("DISABLED", service.get(id).status());
        assertTrue(records.due(Long.MAX_VALUE).isEmpty());
        mvc.perform(authenticated(post(endpoint + "/probe"), empty)).andExpect(status().isConflict());
        mvc.perform(authenticated(post(endpoint + "/sync"), empty)).andExpect(status().isConflict());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void resourceTrendFollowsCommittedInventoryOnlyAndIsolatedSources() throws Exception {
        String id = create("telemetry.example");
        String other = create("second.example");
        String path = BASE + "/" + id;
        String proof = AgentCredential.digest("agent_" + "c".repeat(43));
        long at = System.currentTimeMillis() - 90000;
        String sample =
            "DSM|synology_rtd1296_220j|7.2-64570\nSPACE|1000\nPORTS|1\nRESOURCES|25|8192|2048|1.25|90\nEND\n";
        List<String> capabilities = List.of("heartbeat", "inventory-v1");
        try {
            service.trust(id, PIN);
            agents.pair(id,
                AgentCredential.digest(agents.issue(id).code()),
                proof);
            agents.report(id, proof, capabilities, at, sample);
            assertFalse(detail(id).has("resourceTrend"));
            assertTrue(detail(id).get("snapshot").isNull());
            agents.sync(id);
            agents.sync(id);
            agents.report(id, proof, List.of("heartbeat"), null, null);
            assertEquals(1, detail(id).get("resourceTrend").size());
            for (int i = 1; i <= 60; i++) {
                agents.report(id, proof, capabilities, at + i * 1000L, sample);
            }
            JsonNode current = detail(id);
            assertEquals(60, current.get("resourceTrend").size());
            assertEquals(at + 1000,
                current.at("/resourceTrend/0/sampledAt").asLong());
            assertEquals(at + 60000,
                current.at("/resourceTrend/59/sampledAt").asLong());
            assertEquals(1024000L,
                current.at("/resourceTrend/59/freeBytes").asLong());
            assertEquals(25.0,
                current.at("/snapshot/resources/cpuPercent").asDouble());
            assertEquals(current.at("/snapshot/resources"),
                current.at("/resourceTrend/59/resources"));
            assertFalse(detail(other).has("resourceTrend"));
            assertEquals(current, detail(id));
            service.sync(id);
            JsonNode sshReading = detail(id);
            assertEquals("SSH", sshReading.at("/snapshot/source").asText());
            assertEquals(1, sshReading.get("resourceTrend").size());
            assertEquals(12.5,
                sshReading
                    .at("/resourceTrend/0/resources/cpuPercent")
                    .asDouble());
            ssh.error = DeviceErrorCode.AUTH;
            service.sync(id);
            assertEquals(sshReading.get("resourceTrend"),
                detail(id).get("resourceTrend"));
            success(put(path), config("moved.example"));
            assertFalse(detail(id).has("resourceTrend"));
            assertTrue(detail(id).at("/snapshot/resources").isNull());
            service.sync(id);
            assertFalse(detail(id).has("resourceTrend"));
            assertTrue(detail(id).at("/snapshot/resources").isNull());
            success(put(path), config("moved.example").put("enabled", false));
            assertFalse(detail(id).has("resourceTrend"));
        } finally {
            service.delete(id);
            service.delete(other);
        }
    }

    private JsonNode detail(String id) throws Exception {
        return success(get(BASE + "/" + id), json.createObjectNode());
    }

    @Test
    void manualSshFinishesAcrossAgentRefreshAndKeepsConcurrentSampleOnFailure() throws Exception {
        String id = create("nas.example");
        service.trust(id, PIN);
        String proof = AgentCredential.digest("agent_" + "a".repeat(43));
        agents.pair(id, AgentCredential.digest(agents.issue(id).code()), proof);
        long at = System.currentTimeMillis() - 10000;
        String sample =
            "DSM|synology_rtd1296_220j|7.2-64570\nSPACE|1000\nPORTS|1\nPKG|sample|Sample|1.0|RUNNING|101\nEND\n";
        List<String> capabilities = List.of("heartbeat", "inventory-v1");
        agents.report(id, proof, capabilities, at, sample);
        agents.sync(id);
        ssh.hook = () ->
            agents.report(id,
                proof,
                capabilities,
                at + 1000,
                sample.replace("1.0", "2.0"));
        ssh.error = DeviceErrorCode.AUTH;
        DeviceDto failed = service.sync(id);
        assertEquals("OFFLINE", failed.status());
        assertEquals(at + 1000, failed.lastSyncAt());
        assertEquals("2.0", failed.snapshot().packages().getFirst().version());
        assertEquals("AGENT", failed.snapshot().source());
        assertEquals(failed, service.get(id));
        DeviceDo earlier = records.selectById(id);
        earlier.setLastAttemptAt(at + 2000);
        records.updateById(earlier);
        agents.report(id, proof, capabilities, at + 3000, sample);
        agents.sync(id);
        ssh.error = null;
        ssh.hook = () -> {
            agents.report(id,
                proof,
                capabilities,
                at + 4000,
                sample.replace("1.0", "3.0"));
            assertEquals("3.0",
                service.get(id).snapshot().packages().getFirst().version());
        };
        DeviceDto completed = service.sync(id);
        assertEquals("ONLINE", completed.status());
        assertEquals("SSH", completed.snapshot().source());
        assertEquals("suite",
            completed.snapshot().packages().getFirst().packageId());
        assertEquals(completed, service.get(id));
    }

    @Test
    void scheduledSshDoesNotReplaceAConcurrentAgentRefresh() throws Exception {
        String id = create("nas.example");
        service.trust(id, PIN);
        DeviceDo device = records.selectById(id);
        device.setSyncMinutes(1);
        records.updateById(device);
        String proof = AgentCredential.digest("agent_" + "b".repeat(43));
        agents.pair(id, AgentCredential.digest(agents.issue(id).code()), proof);
        String sample =
            "DSM|synology_rtd1296_220j|7.2-64570\nSPACE|1000\nPORTS|1\nEND\n";
        List<String> capabilities = List.of("heartbeat", "inventory-v1");
        long at = System.currentTimeMillis() - 90000;
        agents.report(id, proof, capabilities, at, sample);
        agents.sync(id);
        assertEquals(List.of(id), records.due(System.currentTimeMillis()));
        ssh.hook = () ->
            agents.report(id, proof, capabilities, at + 80000, sample);
        service.syncIfDue(id);
        assertEquals(at + 80000, service.get(id).lastSyncAt());
        assertEquals("AGENT", service.get(id).snapshot().source());
        assertTrue(records.due(System.currentTimeMillis()).isEmpty());
        ssh.hook = () -> {
            throw new AssertionError("后台排队后得到更新的清单，不应再发起 SSH");
        };
        service.syncIfDue(id);
    }

    @Test
    void sshResultRequiresTheOriginalConnectionEvenWithoutARevisionBump() throws Exception {
        String id = create("nas.example");
        service.trust(id, PIN);
        ssh.hook = () -> {
            assertEquals(1,
                records.update(Wrappers.<DeviceDo>lambdaUpdate()
                        .eq(DeviceDo::getId, id)
                        .set(DeviceDo::getHost, "other.example")));
        };
        assertEquals(DeviceErrorCode.CHANGED.getCode(),
            assertThrows(DeviceException.class, () ->
                service.sync(id)).getErrorCode());
        assertEquals("other.example", service.get(id).host());
        assertNull(service.get(id).snapshot());
    }

    @Test
    void editedWhileCollectingCannotOverwriteChanges() throws Exception {
        String id = create("nas.example");
        service.trust(id, PIN);
        ssh.hook = () -> {
            assertEquals(DeviceErrorCode.BUSY.getCode(),
                assertThrows(DeviceException.class, () ->
                    service.sync(id)).getErrorCode());
            DeviceDo updated = records.selectById(id);
            updated.setEnabled(false);
            records.replaceRevision(updated, updated.getLastSyncAt());
        };
        assertEquals(DeviceErrorCode.CHANGED.getCode(),
            assertThrows(DeviceException.class, () ->
                service.sync(id)).getErrorCode());
        assertEquals("DISABLED", service.get(id).status());
        assertNull(service.get(id).snapshot());
    }

    @Test
    void rejectsBadInputsBeforeOpeningAnSshConnection() throws Exception {
        for (String host : List.of("ssh://other.example",
            "user@host",
            "bad name",
            "::zz",
            "127.0.0.999",
            "../bad",
            "-oProxyCommand=bad")) {
            mvc.perform(authenticated(post(BASE), config(host))).andExpect(status().isBadRequest());
        }
        mvc.perform(authenticated(post(BASE),
                config("valid.example")
                    .put("authType", "PRIVATE_KEY")
                    .put("secret", "not-a-key"))).andExpect(status().isBadRequest());
        assertTrue(service.list().isEmpty());
    }

    @TestConfiguration
    static class LocalConfig {

        @Bean
        @Primary
        FakeSsh ssh() {
            return new FakeSsh();
        }
    }

    static class FakeSsh extends DeviceSshClient {

        DeviceErrorCode error;
        Runnable hook;

        @Override
        public DeviceProbeDto probe(DeviceDo row) {
            return new DeviceProbeDto(row.getHost(),
                PIN,
                10,
                PIN.equals(row.getFingerprint()));
        }

        @Override
        public DeviceInventoryDto inventory(DeviceDo row) {
            assertEquals(PIN, row.getFingerprint());
            hook.run();
            if (error != null) throw new DeviceException(error);
            return new DeviceInventoryDto(row.getFallbackHost(),
                new DeviceSnapshotDto("synology_rtd1296_220j",
                    "rtd1296",
                    "7.2-64570",
                    123456L,
                    List.of(80),
                    List.of(new DevicePackageDto("suite",
                            "Suite",
                            "1.2-3",
                            "RUNNING",
                            List.of(80))),
                    "SSH",
                    new DeviceResourcesDto(12.5, 2097152L, 1048576L, 0.25, 90L)));
        }
    }
}
