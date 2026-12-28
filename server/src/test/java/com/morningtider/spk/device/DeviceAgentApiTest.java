package com.morningtider.spk.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.mapper.PreflightMapper;
import com.morningtider.spk.terminal.vo.TerminalVo;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 隔离验证已登录管理员、匿名访问和已配对 Agent 三种请求不能互相借用权限。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-agent-test",
        "platform.repository-base-url=https://agent.example",
        "platform.upstream.check-cron=-",
        "SPK_AGENT_HTTPS_PROXY_IP=192.0.2.11",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class DeviceAgentApiTest {

    private static final String BASE = "/api/admin/devices";
    private static final String TOKEN = "agent_" + "a".repeat(43);
    private static final String NEXT = "agent_" + "b".repeat(43);
    private static final String SAMPLE =
        "DSM|synology_rtd1296_220j|7.2-64570\nSPACE|108000\nPORTS|1\nPKG|one|Suite|1.0-5|RUNNING|101\nEND\n";

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("platform.upstream.workflow-runner.enabled",
            () -> false);
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + directory.resolve("agent.sqlite"));
        properties.add("platform.storage", () ->
            directory.resolve("artifacts").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            directory.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            directory.resolve("images").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private DeviceAgentMapper records;

    @Resource
    private DeviceMapper devices;

    @Resource
    private DeviceService inventory;

    @Resource
    private AgentBridge bridge;

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private PreflightMapper preflights;

    private MockHttpSession session;
    private Cookie csrf;
    private String id;
    private String admin;
    private String agent;

    @BeforeEach
    void prepare() throws Exception {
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
                    .param("password", "local-agent-test"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        id = create();
        admin = BASE + "/" + id + "/agent";
        agent = "/api/device-agent/" + id;
    }

    private String create() throws Exception {
        return response(auth(post(BASE))
                .contentType(MediaType.APPLICATION_JSON)
                .content(config().toString()))
            .get("id")
            .asText();
    }

    private ObjectNode config() {
        return json
            .createObjectNode()
            .put("name", "test")
            .put("host", "nas.example");
    }

    private JsonNode response(MockHttpServletRequestBuilder request) throws Exception {
        String body = mvc
            .perform(request)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(body.contains(TOKEN));
        assertFalse(body.contains(AgentCredential.digest(TOKEN)));
        return json.readTree(body).get("data");
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request) {
        return request
            .session(session)
            .cookie(csrf)
            .header("X-XSRF-TOKEN", csrf.getValue());
    }

    private String issue() throws Exception {
        return response(auth(post(admin + "/pair")))
            .get("code")
            .asText();
    }

    private ObjectNode key(String token) {
        return json
            .createObjectNode()
            .put("nextDigest", AgentCredential.digest(token));
    }

    private MockHttpServletRequestBuilder send(String uri,
        String token,
        ObjectNode body) {
        return post(uri)
            .secure(true)
            .contentType(MediaType.APPLICATION_JSON)
            .header("Authorization", "Bearer " + token)
            .content(body.toString());
    }

    private ObjectNode sample(long at) {
        ObjectNode report = json
            .createObjectNode()
            .put("capturedAt", at)
            .put("inventory", SAMPLE);
        report.putArray("capabilities").add("heartbeat").add("inventory-v1");
        return report;
    }

    @Test
    void onlyAnExplicitlyEnabledTestAgentCanPollForAcceptance() throws Exception {
        String url = agent + "/acceptance";
        ObjectNode poll = json.createObjectNode().put("sequence", 0);
        response(send(agent + "/pair", issue(), key(TOKEN)));
        Object previous = ReflectionTestUtils.getField(bridge, "enabled");
        try {
            ReflectionTestUtils.setField(bridge, "enabled", id);
            mvc.perform(send(url, TOKEN, poll)).andExpect(status().isConflict());
            DeviceDo device = devices.selectById(id);
            device.setEnvironment("TEST");
            device.setEnabled(true);
            devices.updateById(device);
            ReflectionTestUtils.setField(bridge, "enabled", "");
            mvc.perform(send(url, TOKEN, poll)).andExpect(status().isConflict());
            ReflectionTestUtils.setField(bridge, "enabled", id);
            assertEquals("AGENT",
                response(auth(get(BASE)))
                    .at("/0/acceptanceChannel")
                    .asText());
            assertEquals(0,
                mvc
                    .perform(send(url, TOKEN, poll))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray()
                    .length);
            ObjectNode old = poll
                .deepCopy()
                .put("ticket", "stale")
                .put("sequence", 1)
                .put("lines", "OK\n");
            mvc.perform(send(url, TOKEN, old)).andExpect(status().isConflict());
            response(auth(delete(admin)));
            mvc.perform(send(url, TOKEN, poll)).andExpect(status().isUnauthorized());
            assertEquals("UNPAIRED",
                response(auth(get(BASE)))
                    .at("/0/acceptanceChannel")
                    .asText());
        } finally {
            ReflectionTestUtils.setField(bridge, "enabled", previous);
        }
    }

    @Test
    void secureSingleUsePairingRotationAndUnbinding() throws Exception {
        String expired = issue();
        DeviceAgentDo pending = records.selectById(id);
        pending.setExpiresAt(System.currentTimeMillis() - 1);
        records.updateById(pending);
        mvc.perform(send(agent + "/pair", expired, key(TOKEN))).andExpect(status().isUnauthorized());
        String previous = issue();
        String code = issue();
        mvc.perform(send(agent + "/pair", previous, key(TOKEN))).andExpect(status().isUnauthorized());
        mvc.perform(send(agent + "/pair", code, key(TOKEN))
                .secure(false)
                .header("X-Forwarded-Proto", "https")).andExpect(status().isUnauthorized());
        mvc.perform(send(agent + "/pair", code, key(TOKEN))
                .secure(false)
                .header("X-Forwarded-Proto", "https", "http")
                .with(r -> {
                    r.setRemoteAddr("192.0.2.11");
                    return r;
                })).andExpect(status().isUnauthorized());
        response(send(agent + "/pair", code, key(TOKEN))
                .secure(false)
                .header("X-Forwarded-Proto", "https")
                .with(r -> {
                    r.setRemoteAddr("192.0.2.11");
                    return r;
                }));
        assertNull(records.selectById(id).getPairDigest());
        assertEquals(AgentCredential.digest(TOKEN),
            records.selectById(id).getTokenDigest());
        mvc.perform(send(agent + "/pair", code, key(TOKEN))).andExpect(status().isUnauthorized());
        mvc.perform(auth(post(admin + "/pair"))).andExpect(status().isConflict());
        response(send(agent + "/rotate", TOKEN, key(NEXT)));
        assertNotNull(records.selectById(id).getRotatedAt());
        mvc.perform(send(agent + "/report", TOKEN, sample(System.currentTimeMillis()))).andExpect(status().isUnauthorized());
        response(send(agent + "/report", NEXT, sample(System.currentTimeMillis())));
        JsonNode state = response(auth(get(admin)));
        assertEquals(true, state.get("online").asBoolean());
        assertEquals("inventory-v1", state.at("/capabilities/1").asText());
        response(auth(delete(admin)));
        mvc.perform(send(agent + "/report", NEXT, sample(System.currentTimeMillis()))).andExpect(status().isUnauthorized());
        assertNull(records.selectById(id));
    }

    @Test
    void agentCannotAccessAdminAndUserCannotSubmitForAgent() throws Exception {
        mvc.perform(get(admin)).andExpect(status().isUnauthorized());
        mvc.perform(post(admin + "/pair").session(session)).andExpect(status().isForbidden());
        response(send(agent + "/pair", issue(), key(TOKEN)));
        mvc.perform(send(admin + "/sync", TOKEN, json.createObjectNode())).andExpect(status().is4xxClientError());
        mvc.perform(delete(admin)
                .secure(true)
                .header("Authorization", "Bearer " + TOKEN)).andExpect(status().is4xxClientError());
        mvc.perform(auth(post(agent + "/report")
                    .secure(true)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))).andExpect(status().isUnauthorized());
        mvc.perform(send("/api/device-agent/" + create() + "/report",
                TOKEN,
                sample(System.currentTimeMillis()))).andExpect(status().isUnauthorized());
        mvc.perform(send(agent + "/shell", TOKEN, json.createObjectNode())).andExpect(status().isUnauthorized());
        mvc.perform(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis()).put("inventory", "partial"))).andExpect(status().isBadRequest());
        mvc.perform(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis()).put("command", "noop"))).andExpect(status().isBadRequest());
        mvc.perform(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis() - 190000))).andExpect(status().isBadRequest());
        mvc.perform(auth(put(BASE + "/" + id))
                .contentType(MediaType.APPLICATION_JSON)
                .content(config().put("secret", "unused").toString())).andExpect(status().isBadRequest());
        response(auth(put(BASE + "/" + id))
                .contentType(MediaType.APPLICATION_JSON)
                .content(config().put("enabled", false).toString()));
        mvc.perform(send(agent + "/report", TOKEN, sample(System.currentTimeMillis()))).andExpect(status().isUnauthorized());
        mvc.perform(auth(post(admin + "/sync"))).andExpect(status().isConflict());
    }

    @Test
    void reportNeverReplacesSshOrRewritesSampleTime() throws Exception {
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 5000;
        response(send(agent + "/report", TOKEN, sample(at)));
        assertNull(inventory.get(id).snapshot());
        for (int i = 0; i < 2; i++) {
            JsonNode device = response(auth(post(admin + "/sync")));
            assertEquals(at, device.get("lastSyncAt").asLong());
            assertEquals("AGENT", device.at("/snapshot/source").asText());
        }
        DeviceDo ssh = devices.selectById(id);
        ssh.setConnectedHost("nas.example");
        ssh.setLastSyncAt(at + 2000);
        ssh.setSnapshotJson(ssh.getSnapshotJson().replace("AGENT", "SSH"));
        assertEquals(1, devices.replaceRevision(ssh, at));
        response(send(agent + "/report", TOKEN, sample(at + 1000)));
        mvc.perform(auth(post(admin + "/sync"))).andExpect(status().isConflict());
        response(send(agent + "/report", TOKEN, sample(at + 3000)));
        assertEquals(at + 2000, inventory.get(id).lastSyncAt());
        assertEquals("SSH", inventory.get(id).snapshot().source());
        response(auth(delete(admin)));
        assertEquals("SSH", inventory.get(id).snapshot().source());
    }

    @Test
    void onlySelectedAgentRollsForwardWithoutChangingConfigurationRevision() throws Exception {
        String detail = BASE + "/" + id;
        mvc.perform(get(detail)).andExpect(status().isUnauthorized());
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 10000;
        response(send(agent + "/report", TOKEN, sample(at)));
        response(send(agent + "/report", TOKEN, sample(at + 1000)));
        assertTrue(response(auth(get(detail)))
                .get("snapshot")
                .isNull());
        response(auth(post(admin + "/sync")));
        DeviceDo original = devices.selectById(id);
        response(send(agent + "/rotate", TOKEN, key(NEXT)));
        String updated = SAMPLE.replace("one|Suite|1.0-5",
            "other|Second|2.0-1");
        response(send(agent + "/report",
                NEXT,
                sample(at + 2000).put("inventory", updated)));
        JsonNode current = response(auth(get(detail)));
        assertEquals(response(auth(get(BASE))).get(0), current);
        assertEquals(at + 2000, current.get("lastSyncAt").asLong());
        assertEquals(at + 2000, current.get("lastAttemptAt").asLong());
        assertEquals("AGENT", current.at("/snapshot/source").asText());
        assertEquals("other",
            current.at("/snapshot/packages/0/packageId").asText());
        assertEquals(original.getRevision(), inventory.get(id).revision());
        assertEquals(0,
            devices.replaceRevision(original, original.getLastSyncAt()));
        assertEquals(0,
            preflights.save(id,
                original.getRevision(),
                json
                    .createObjectNode()
                    .put("sampledAt", original.getLastSyncAt())
                    .toString()));
        response(auth(post(admin + "/sync")));
        assertEquals(original.getRevision(), inventory.get(id).revision());
        response(auth(delete(admin)));
        response(send(agent + "/pair", issue(), key(TOKEN)));
        response(send(agent + "/report", TOKEN, sample(at + 3000)));
        assertNull(inventory.get(id).snapshot());
    }

    @Test
    void heartbeatIncompleteOrReplayedReportsCannotRefreshOrRemoveAdoptedInventory() throws Exception {
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 5000;
        response(send(agent + "/report", TOKEN, sample(at)));
        response(auth(post(admin + "/sync")));
        DeviceDo original = devices.selectById(id);
        ObjectNode heartbeat = json.createObjectNode();
        heartbeat.putArray("capabilities").add("heartbeat");
        response(send(agent + "/report", TOKEN, heartbeat));
        mvc.perform(send(agent + "/report", TOKEN, sample(at - 1))).andExpect(status().isConflict());
        mvc.perform(send(agent + "/report", TOKEN, sample(at))).andExpect(status().isConflict());
        mvc.perform(send(agent + "/report",
                TOKEN,
                sample(at + 1).put("inventory", SAMPLE.replace("END", "")))).andExpect(status().isBadRequest());
        mvc.perform(send(agent + "/report",
                TOKEN,
                sample(at + 2).put("inventory",
                    SAMPLE.replace("synology_rtd1296_220j",
                        "synology_r1000_923+"))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0100021"));
        assertEquals(at, records.selectById(id).getSnapshotAt());
        assertEquals(at, inventory.get(id).lastSyncAt());
        assertEquals(at, inventory.get(id).lastAttemptAt());
        assertEquals(original.getRevision(), inventory.get(id).revision());
        assertEquals(original.getSnapshotJson(),
            devices.selectById(id).getSnapshotJson());
    }

    @Test
    void newerSshAttemptAndConnectionResetFenceAutomaticAdoption() throws Exception {
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 10000;
        response(send(agent + "/report", TOKEN, sample(at)));
        response(auth(post(admin + "/sync")));
        DeviceDo failed = devices.selectById(id);
        failed.setError("offline");
        failed.setConnectedHost(null);
        failed.setLastAttemptAt(at + 2000);
        assertEquals(1, devices.replaceRevision(failed, at));
        response(send(agent + "/report", TOKEN, sample(at + 1000)));
        assertEquals("OFFLINE", inventory.get(id).status());
        assertEquals(at, inventory.get(id).lastSyncAt());
        response(send(agent + "/report", TOKEN, sample(at + 3000)));
        assertEquals("OFFLINE", inventory.get(id).status());
        assertEquals("offline", inventory.get(id).error());
        assertEquals(at, inventory.get(id).lastSyncAt());
        assertEquals(at + 3000, records.selectById(id).getSnapshotAt());
        response(auth(post(admin + "/sync")));
        assertEquals("ONLINE", inventory.get(id).status());
        assertEquals(at + 3000, inventory.get(id).lastSyncAt());
        response(auth(put(BASE + "/" + id))
                .contentType(MediaType.APPLICATION_JSON)
                .content(config().put("host", "moved.example").toString()));
        response(send(agent + "/report", TOKEN, sample(at + 4000)));
        assertEquals("NEVER", inventory.get(id).status());
        assertEquals(at + 3000, inventory.get(id).lastSyncAt());
        response(auth(post(admin + "/sync")));
        assertEquals(at + 4000, inventory.get(id).lastSyncAt());
    }

    @Test
    void acceptanceOwnsSampleUntilDeviceLockIsReleased() throws Exception {
        ObjectNode approval = confirmation();
        DeviceDo configured = devices.selectById(id);
        configured.setSyncMinutes(1);
        devices.updateById(configured);
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 90000;
        response(send(agent + "/report", TOKEN, sample(at)));
        response(auth(post(admin + "/sync")));
        long now = System.currentTimeMillis();
        assertEquals(List.of(id), devices.due(now));
        DeviceDo pending = devices.dueDevice(id, now);
        pending.setLastAttemptAt(now);
        AcceptanceTaskDo task = new AcceptanceTaskDo();
        task.setId("task");
        task.setDeviceId(id);
        task.setDeviceName("test");
        task.setDeviceKey(PIN);
        task.setHost("nas.example");
        task.setProjectId("project");
        task.setRunId("run");
        task.setNodeId("node");
        task.setArtifactId("candidate");
        task.setPackageId("one");
        task.setVersion("2.0");
        task.setSha256("f".repeat(64));
        task.setIdentityHash("e".repeat(64));
        task.setMessage("设备预检");
        task.setPolicyJson("{}");
        task.setChecksJson("[]");
        task.setState("PREFLIGHT");
        tasks.insert(task);
        mvc.perform(collector("upgrade", approval))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0100055"));
        assertTrue(devices.due(now).isEmpty());
        assertNull(devices.dueDevice(id, now));
        assertNull(devices.finishSsh(pending, now, true));
        inventory.syncIfDue(id);
        String newer = SAMPLE.replace("END",
            "RESOURCES|12.5|8000|3000|0.12|50\nEND");
        response(send(agent + "/report",
                TOKEN,
                sample(at + 1000).put("inventory", newer)));
        assertEquals(at + 1000, records.selectById(id).getSnapshotAt());
        assertEquals(at, inventory.get(id).lastSyncAt());
        assertFalse(response(auth(get(BASE + "/" + id))).has("resourceTrend"));
        assertNull(inventory.get(id).snapshot().resources());
        response(auth(post(admin + "/sync")));
        assertEquals(at + 1000, inventory.get(id).lastSyncAt());
        assertEquals(12.5,
            inventory.get(id).snapshot().resources().cpuPercent());
        task.setState("INSTALLING");
        tasks.updateById(task);
        assertTrue(devices.due(now).isEmpty());
        response(send(agent + "/report", TOKEN, sample(at + 2000)));
        assertEquals(at + 1000, inventory.get(id).lastSyncAt());
        task.setState("RECONCILING");
        tasks.updateById(task);
        assertTrue(devices.due(now).isEmpty());
        response(send(agent + "/report", TOKEN, sample(at + 2500)));
        assertEquals(at + 1000, inventory.get(id).lastSyncAt());
        task.setState("PASSED");
        tasks.updateById(task);
        assertEquals(List.of(id), devices.due(now));
        response(send(agent + "/report", TOKEN, sample(at + 3000)));
        assertEquals(at + 3000, inventory.get(id).lastSyncAt());
    }

    @Test
    void heartbeatNeverRefreshesAnOldSnapshotAndRevokeClearsEvenAfterSshFailure() throws Exception {
        response(send(agent + "/pair", issue(), key(TOKEN)));
        response(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis() - 5000)));
        response(auth(post(admin + "/sync")));
        DeviceAgentDo cache = records.selectById(id);
        cache.setSnapshotAt(System.currentTimeMillis() - 200000);
        records.updateById(cache);
        ObjectNode heartbeat = json.createObjectNode();
        heartbeat.putArray("capabilities").add("heartbeat");
        response(send(agent + "/report", TOKEN, heartbeat));
        mvc.perform(auth(post(admin + "/sync"))).andExpect(status().isConflict());
        DeviceDo row = devices.selectById(id);
        row.setConnectedHost(null);
        row.setError("offline");
        assertEquals(1, devices.replaceRevision(row, row.getLastSyncAt()));
        response(auth(delete(admin)));
        assertNull(inventory.get(id).snapshot());
    }

    private static final String PIN = "SHA256:" + "D".repeat(43);

    @Resource
    private FakeSsh ssh;

    @Resource
    private DeviceAgentService agents;

    private ObjectNode confirmation() {
        DeviceDo target = devices.selectById(id);
        target.setUsername("nas-user");
        target.setCiphertext("test-ciphertext");
        target.setFingerprint(PIN);
        devices.updateById(target);
        return json
            .createObjectNode()
            .put("username", target.getUsername())
            .put("host", target.getHost())
            .put("port", target.getPort())
            .put("environment", target.getEnvironment())
            .put("fingerprint", PIN)
            .put("password", "local-agent-test")
            .put("productionConfirmed", true);
    }

    private MockHttpServletRequestBuilder setup(ObjectNode confirmation) {
        return auth(post(admin + "/setup"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(confirmation.toString());
    }

    private MockHttpServletRequestBuilder collector(String action,
        ObjectNode approval) {
        return auth(post(admin + "/collector/" + action))
            .contentType(MediaType.APPLICATION_JSON)
            .content(approval.toString());
    }

    private String verifyCollectorPayload(byte[] input,
        boolean upgrade) throws Exception {
        String text = new String(input, StandardCharsets.UTF_8);
        String prefix =
            new ClassPathResource("device/setup_agent.py").getContentAsString(StandardCharsets.UTF_8) + "\ncollector('";
        assertTrue(text.startsWith(prefix));
        assertTrue(text.endsWith("')\n"));
        JsonNode payload = json.readTree(Base64.getDecoder().decode(text.substring(prefix.length(), text.length() - 3)));
        assertEquals(upgrade ? 6 : 4, payload.size());
        assertEquals(upgrade, payload.get("upgrade").asBoolean());
        assertEquals(id, payload.get("device").asText());
        assertEquals("https://agent.example", payload.get("url").asText());
        String inventory = new ClassPathResource("device/inventory.sh").getContentAsString(StandardCharsets.UTF_8);
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(inventory.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, payload.get("sha256").asText());
        if (upgrade) {
            assertEquals(inventory, payload.get("inventory").asText());
            assertEquals(new ClassPathResource("device/sspks_agent.py").getContentAsString(StandardCharsets.UTF_8),
                payload.get("agent").asText());
        }
        return expected;
    }

    @Test
    void collectorNeverConnectsImplicitlyOrWithChangedAuthority() throws Exception {
        ObjectNode approval = confirmation();
        ssh.hook = input -> {
            throw new AssertionError("未授权时禁止连接设备");
        };
        mvc.perform(collector("upgrade", approval)).andExpect(status().isConflict());
        response(send(agent + "/pair", issue(), key(TOKEN)));
        mvc.perform(collector("check", approval)).andExpect(status().isConflict());
        response(send(agent + "/report", TOKEN, sample(System.currentTimeMillis())));
        response(auth(get(admin)));
        response(auth(get(BASE + "/" + id)));
        for (String action : List.of("check", "upgrade")) {
            mvc.perform(collector(action,
                    approval.deepCopy().put("inventory", "foreign"))).andExpect(status().isBadRequest());
            mvc.perform(collector(action,
                    approval.deepCopy().put("productionConfirmed", false))).andExpect(status().isForbidden());
            mvc.perform(collector(action,
                    approval.deepCopy().put("fingerprint", "other"))).andExpect(status().isForbidden());
            mvc.perform(collector(action, approval.deepCopy().put("password", "wrong"))).andExpect(status().isForbidden());
            mvc.perform(post(admin + "/collector/" + action)
                    .session(session)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(approval.toString())).andExpect(status().isForbidden());
        }
    }

    @Test
    void collectorUsesBundledFilesAndRequiresNewResourceReportWithoutChangingSource() throws Exception {
        ObjectNode approval = confirmation();
        response(send(agent + "/pair", issue(), key(TOKEN)));
        long at = System.currentTimeMillis() - 5000;
        response(send(agent + "/report", TOKEN, sample(at)));
        ssh.hook = input -> {
            verifyCollectorPayload(input, false);
            return 32;
        };
        JsonNode check = response(collector("check", approval));
        assertEquals("UPDATE_AVAILABLE", check.get("state").asText());
        assertEquals(at, check.get("snapshotAt").asLong());
        ssh.hook = input -> {
            assertEquals(check.get("sha256").asText(),
                verifyCollectorPayload(input, true));
            assertThrows(DeviceException.class, () -> agents.issue(id));
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat", "inventory-v1"),
                System.currentTimeMillis(),
                SAMPLE.replace("END", "RESOURCES|12.5|8000|3000|0.12|50\nEND"));
            return 33;
        };
        JsonNode updated = response(collector("upgrade", approval));
        assertEquals("UPDATED", updated.get("state").asText());
        assertTrue(updated.get("snapshotAt").asLong() > at);
        assertNull(inventory.get(id).snapshot());
        assertEquals(AgentCredential.digest(TOKEN),
            records.selectById(id).getTokenDigest());
        ssh.hook = input -> 0;
        for (String action : List.of("check", "upgrade")) {
            JsonNode current = response(collector(action, approval));
            assertEquals("CURRENT", current.get("state").asText());
            assertEquals(updated.get("snapshotAt"), current.get("snapshotAt"));
        }
    }

    @Test
    void failedCollectorUpgradeAndUnverifiedReportsNeverCountAsSuccess() throws Exception {
        ObjectNode approval = confirmation();
        response(send(agent + "/pair", issue(), key(TOKEN)));
        response(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis() - 5000)));
        for (Map.Entry<Integer, String> entry : Map.of(34,
            "0100051",
            35,
            "0100052",
            36,
            "0100053",
            37,
            "0100024",
            33,
            "0100054",
            -1,
            "0100054").entrySet()) {
            ssh.hook = input -> entry.getKey();
            mvc.perform(collector("upgrade", approval)).andExpect(jsonPath("$.errorCode").value(entry.getValue()));
        }
        ssh.hook = input -> {
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat", "inventory-v1"),
                System.currentTimeMillis(),
                SAMPLE);
            return 33;
        };
        mvc.perform(collector("upgrade", approval)).andExpect(jsonPath("$.errorCode").value("0100054"));
        ssh.hook = input -> {
            DeviceDo changed = devices.selectById(id);
            changed.setRevision(changed.getRevision() + 1);
            devices.updateById(changed);
            return 0;
        };
        mvc.perform(collector("check", approval)).andExpect(status().isConflict());
    }

    private String code(byte[] input) throws Exception {
        return code(input, false);
    }

    private String code(byte[] input, boolean repairEmpty) throws Exception {
        String text = new String(input, StandardCharsets.UTF_8);
        assertFalse(text.contains("local-agent-test"));
        assertFalse(text.contains("test-ciphertext"));
        String prefix =
            new ClassPathResource("device/setup_agent.py").getContentAsString(StandardCharsets.UTF_8) + "\ninstall('";
        assertTrue(text.startsWith(prefix));
        assertTrue(text.endsWith("')\n"));
        JsonNode payload = json.readTree(Base64.getDecoder().decode(text.substring(prefix.length(), text.length() - 3)));
        assertEquals(repairEmpty ? 7 : 6, payload.size());
        assertEquals(repairEmpty, payload.path("repairEmpty").asBoolean(false));
        assertEquals(id, payload.get("device").asText());
        assertEquals("https://agent.example", payload.get("url").asText());
        assertEquals("", payload.get("ca").asText());
        assertEquals(new ClassPathResource("device/sspks_agent.py").getContentAsString(StandardCharsets.UTF_8),
            payload.get("agent").asText());
        assertEquals(new ClassPathResource("device/inventory.sh").getContentAsString(StandardCharsets.UTF_8),
            payload.get("inventory").asText());
        return payload.get("code").asText();
    }

    @Test
    void checkIsReadOnlyAndUsesOnlyTrustedDevices() throws Exception {
        String path = admin + "/check";
        ssh.hook = input -> {
            throw new AssertionError("未信任设备不可连接");
        };
        mvc.perform(auth(post(path))).andExpect(status().isConflict());
        confirmation();
        mvc.perform(post(path).session(session)).andExpect(status().isForbidden());
        String expected =
            new ClassPathResource("device/setup_agent.py").getContentAsString(StandardCharsets.UTF_8) +
            "\ncheck(\"" +
            id +
            "\")\n";
        ssh.hook = input -> {
            assertEquals(expected, new String(input, StandardCharsets.UTF_8));
            return 0;
        };
        mvc.perform(auth(post(path))).andExpect(status().isOk());
        assertNull(records.selectById(id));
        String previous = issue();
        ssh.hook = input -> 22;
        mvc.perform(auth(post(path)))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.errorCode").value("0100040"));
        assertEquals(AgentCredential.digest(previous),
            records.selectById(id).getPairDigest());
    }

    @Test
    void setupRequiresFreshAdministratorAuthorizationAndConfirmedTarget() throws Exception {
        ObjectNode auth = confirmation();
        ssh.hook = input -> {
            throw new AssertionError("授权失败不可连接设备");
        };
        mvc.perform(setup(auth.deepCopy().put("url", "https://client.example"))).andExpect(status().isBadRequest());
        mvc.perform(setup(auth.deepCopy().put("password", "wrong"))).andExpect(status().isForbidden());
        mvc.perform(setup(auth.deepCopy().put("productionConfirmed", false))).andExpect(status().isForbidden());
        mvc.perform(setup(auth.deepCopy().put("fingerprint", "untrusted"))).andExpect(status().isForbidden());
        mvc.perform(setup(auth.deepCopy().put("host", "other.example"))).andExpect(status().isForbidden());
        mvc.perform(post(admin + "/setup")
                .session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(auth.toString())).andExpect(status().isForbidden());
        assertNull(records.selectById(id));
    }

    @Test
    void tighteningAnExistingEmptyAgentDirectoryRequiresExplicitInitialSetupAuthorization() throws Exception {
        ObjectNode auth = confirmation();
        ssh.hook = input -> {
            throw new AssertionError("管理员认证失败不得配置目录");
        };
        mvc.perform(setup(auth.deepCopy().put("password", "wrong")).param("repairEmpty",
                "true")).andExpect(status().isForbidden());
        ssh.hook = input -> {
            assertTrue(code(input, true).startsWith("pair_"));
            return 11;
        };
        mvc.perform(setup(auth).param("repairEmpty", "true"))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.errorCode").value("0100028"));
        assertNull(records.selectById(id));
        response(send(agent + "/pair", issue(), key(TOKEN)));
        ssh.hook = input -> {
            throw new AssertionError("已配对设备不可修复已有目录权限");
        };
        mvc.perform(setup(auth).param("repairEmpty", "true")).andExpect(status().isForbidden());
    }

    @Test
    void setupRequiresNewSnapshotAndCannotOverwriteConcurrentPairing() throws Exception {
        ObjectNode auth = confirmation();
        String previous = issue();
        ssh.hook = input -> {
            String value = code(input);
            assertTrue(value.startsWith("pair_"));
            assertFalse(previous.equals(value));
            assertThrows(DeviceException.class, () -> agents.issue(id));
            assertThrows(DeviceException.class, () ->
                agents.setup(id,
                    "admin",
                    json
                        .treeToValue(auth, TerminalVo.Open.class)
                        .authorization(),
                    false));
            agents.pair(id,
                AgentCredential.digest(value),
                AgentCredential.digest(TOKEN));
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat", "inventory-v1"),
                System.currentTimeMillis(),
                SAMPLE);
            return 0;
        };
        JsonNode state = response(setup(auth));
        assertTrue(state.get("paired").asBoolean());
        assertTrue(state.get("online").asBoolean());
        assertFalse(state.get("snapshotAt").isNull());
        assertFalse(state.toString().contains("pair_"));
        assertNull(inventory.get(id).snapshot());
        assertNull(records.selectById(id).getPairDigest());
        mvc.perform(setup(auth)).andExpect(status().isConflict());
    }

    @Test
    void setupReportsInterpreterAndStorageFailuresWithoutLeavingUnusedPairing() throws Exception {
        ObjectNode auth = confirmation();
        Map<Integer, String> failures = Map.ofEntries(Map.entry(10, "0100027"),
            Map.entry(11, "0100028"),
            Map.entry(19, "0100037"),
            Map.entry(20, "0100038"),
            Map.entry(21, "0100039"),
            Map.entry(22, "0100040"),
            Map.entry(23, "0100041"),
            Map.entry(24, "0100042"),
            Map.entry(25, "0100043"),
            Map.entry(26, "0100044"),
            Map.entry(27, "0100045"),
            Map.entry(28, "0100046"),
            Map.entry(29, "0100047"),
            Map.entry(30, "0100048"),
            Map.entry(31, "0100049"));
        for (Map.Entry<Integer, String> failure : failures.entrySet()) {
            ssh.hook = input -> failure.getKey();
            mvc.perform(setup(auth))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.errorCode").value(failure.getValue()));
            assertNull(records.selectById(id));
        }
    }

    @Test
    void setupCleansOnlyUnconsumedPairingAndNeverAcceptsHeartbeatAlone() throws Exception {
        ObjectNode auth = confirmation();
        ssh.hook = input -> 13;
        mvc.perform(setup(auth))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.errorCode").value("0100030"));
        assertNull(records.selectById(id));
        ssh.hook = input -> {
            agents.pair(id,
                AgentCredential.digest(code(input)),
                AgentCredential.digest(TOKEN));
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat"),
                null,
                null);
            return 0;
        };
        mvc.perform(setup(auth))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.errorCode").value("0100033"));
        assertEquals(AgentCredential.digest(TOKEN),
            records.selectById(id).getTokenDigest());
    }

    @Test
    void offlineRestartPreservesIdentityAndRejectsReusedSnapshots() throws Exception {
        ObjectNode auth = confirmation();
        response(send(agent + "/pair", issue(), key(TOKEN)));
        response(send(agent + "/report",
                TOKEN,
                sample(System.currentTimeMillis() - 10000)));
        DeviceAgentDo old = records.selectById(id);
        old.setLastSeenAt(System.currentTimeMillis() - 200000);
        records.updateById(old);
        ssh.hook = input -> {
            assertEquals("", code(input));
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat"),
                null,
                null);
            return 0;
        };
        mvc.perform(setup(auth))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.errorCode").value("0100033"));
        records.updateById(old);
        ssh.hook = input -> {
            assertEquals("", code(input));
            agents.report(id,
                AgentCredential.digest(TOKEN),
                List.of("heartbeat", "inventory-v1"),
                System.currentTimeMillis(),
                SAMPLE);
            return 0;
        };
        JsonNode state = response(setup(auth));
        assertTrue(state.get("snapshotAt").asLong() > old.getSnapshotAt());
        assertEquals(old.getPairedAt().longValue(),
            state.get("pairedAt").asLong());
        assertEquals(old.getTokenDigest(),
            records.selectById(id).getTokenDigest());
    }

    @TestConfiguration
    static class LocalConfig {

        @Bean
        @Primary
        FakeSsh ssh() {
            return new FakeSsh();
        }
    }

    @FunctionalInterface
    interface InstallHook {
        int run(byte[] input) throws Exception;
    }

    static class FakeSsh extends DeviceSshClient {

        InstallHook hook;

        @Override
        public int installAgent(DeviceDo row, byte[] input) {
            try {
                return hook.run(input);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        }
    }
}
