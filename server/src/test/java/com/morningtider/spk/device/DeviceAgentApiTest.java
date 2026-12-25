package com.morningtider.spk.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.acceptance.execution.AgentBridge;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
        devices.replaceRevision(ssh);
        response(send(agent + "/report", TOKEN, sample(at + 1000)));
        mvc.perform(auth(post(admin + "/sync"))).andExpect(status().isConflict());
        response(auth(delete(admin)));
        assertEquals("SSH", inventory.get(id).snapshot().source());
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
        devices.replaceRevision(row);
        response(auth(delete(admin)));
        assertNull(inventory.get(id).snapshot());
    }
}
