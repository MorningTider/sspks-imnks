package com.morningtider.spk.repository;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withTooManyRequests;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import com.morningtider.spk.ai.dto.AiProviderSettingsDto;
import com.morningtider.spk.ai.entity.AiProviderDo;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.ai.mapper.AiProviderMapper;
import com.morningtider.spk.ai.service.AiDraftService;
import com.morningtider.spk.ai.service.impl.AiProviderServiceImpl;
import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.impl.PackageStoreImpl;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import com.morningtider.spk.auth.mapper.AdminAccountMapper;
import com.morningtider.spk.build.component.BuildDependencyMirrorClient;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.BuildLogStream;
import com.morningtider.spk.build.dto.BuildAutomationDto;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildLogMetrics;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.scheduling.BuildLogRetention;
import com.morningtider.spk.build.scheduling.LocalBuildScheduler;
import com.morningtider.spk.build.scheduling.PythonBuildExecutor;
import com.morningtider.spk.build.service.BuildAutomationService;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.build.vo.BuildClaimVo;
import com.morningtider.spk.build.vo.BuildPipelineRequest;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.component.PlatformWarningMonitor;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.mapper.PlatformEventMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.ResourceFetchService;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalImportService;
import com.morningtider.spk.upstream.component.GithubAssetDownloader;
import com.morningtider.spk.upstream.component.WorkflowPackageVersions;
import com.morningtider.spk.upstream.component.WorkflowPublication;
import com.morningtider.spk.upstream.dto.GitCredentialDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationDeliveryDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult;
import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;
import com.morningtider.spk.upstream.entity.UpstreamImportDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamImportMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.WorkflowOnboardingService;
import com.morningtider.spk.upstream.service.impl.GithubUpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import com.morningtider.spk.upstream.service.impl.UpstreamAnalysisServiceImpl;
import com.morningtider.spk.upstream.service.impl.UpstreamAssetImportServiceImpl;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "SPK_GIT_ALLOWED_ORIGINS=https://github.com,https://forge.fixture.example:9443",
        "platform.admin-password=local-test-password",
        "SPK_AI_MASTER_KEY=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "SPK_AI_RECIPE_RATES=[" +
            "{\"provider\":\"Rated fixture\",\"model\":\"fixture-model\",\"currency\":\"CNY\"," +
            "\"inputPerMillion\":0.8,\"outputPerMillion\":1.6}," +
            "{\"provider\":\"Free fixture\",\"model\":\"fixture-model\",\"currency\":\"USD\"," +
            "\"inputPerMillion\":0,\"outputPerMillion\":0}]",
        "SPK_AI_RECIPE_DAILY_BUDGETS=[{\"projectId\":\"fee-budget-fixture\",\"currency\":\"CNY\",\"amount\":0.0012}]",
        "platform.repository-base-url=https://spk.example",
        "platform.private-package-ids=library-demo-native",
        "platform.upstream.check-cron=-",
        "platform.upstream.check-zone=UTC",
        "SPK_EXTERNAL_CATALOG_HOSTS=saved-catalog.example",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example.test",
        "SPK_EXTERNAL_SOURCE_MASTER_KEY=" +
            "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
        "SPK_GIT_CREDENTIAL_MASTER_KEY=" +
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        "SPK_WORKER_PASSWORD=" +
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        "SPK_WORKER_REGISTRATIONS=worker-east=" +
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa," +
            "worker-west=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
class DsmPublishingFlowTest {

    @Resource
    private UpgradeDeclarations bindingCatalog;

    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path directory;

    @Resource
    private MockMvc mvc;

    @Resource
    private PlatformEventService platformEvents;

    @Resource
    private WorkflowPackageVersions packageVersions;

    @Resource
    private WorkflowPublication publication;

    @Resource
    private PackageStore packageStore;

    @Resource
    private PackageStoreImpl packageStoreImpl;

    @Resource
    private UpstreamScheduleService upstreamScheduleService;

    @Resource
    private UpstreamProjectService upstreamProjectService;

    @Resource
    private UpstreamWorkflowService workflowService;

    @Resource
    private WorkflowOnboardingService onboarding;

    @Resource
    private BuildPipelineService onboardingPipelines;

    @Resource
    private VerificationService verificationService;

    @Resource
    private WorkflowNotificationService workflowNotifications;

    @Resource
    private ExternalImportService externalImportService;

    @Resource
    private ExternalCatalogService externalCatalogService;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private JdbcTemplate jdbcTemplate;

    @jakarta.annotation.Resource
    private com.morningtider.spk.platform.service.DeliveryHealthService deliveryHealth;

    @Resource
    private PlatformTransactionManager transactionManager;

    @Resource
    private BuildAutomationService buildAutomationService;

    @Resource
    private BuildTaskService buildTaskService;

    @Resource
    private BuildTaskMapper buildTasks;

    @Resource
    private SqlSession sqlSession;

    @Resource
    private BuildLogStream logStream;

    @Resource
    private BuildLogRetention buildLogRetention;

    @Resource
    private BuildImageService buildImages;

    @Resource
    private GitCredentialService gitCredentialService;

    @Resource
    private GithubUpstreamVersionService github;

    private Object originalGithubRoutes;
    private Object originalGithubClient;

    // 发布夹具只允许访问每个测试绑定的模拟响应，不能按宿主机代理创建新的真实客户端。
    @BeforeEach
    void isolateGithubTransport() {
        originalGithubRoutes = ReflectionTestUtils.getField(github,
            "networkRoutes");
        originalGithubClient = ReflectionTestUtils.getField(github, "client");
        NetworkRoutes routes = Mockito.mock(NetworkRoutes.class);
        Mockito.when(routes.githubRoutes()).thenReturn(List.of(Proxy.NO_PROXY));
        Mockito.when(routes.githubTimeoutSeconds()).thenReturn(ServicePolicy.DEFAULT_GITHUB_TIMEOUT);
        RestClient.Builder blocked = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer.bindTo(blocked).build();
        ReflectionTestUtils.setField(github, "networkRoutes", routes);
        ReflectionTestUtils.setField(github, "client", blocked.build());
    }

    @AfterEach
    void restoreGithubTransport() {
        ReflectionTestUtils.setField(github, "client", originalGithubClient);
        ReflectionTestUtils.setField(github,
            "networkRoutes",
            originalGithubRoutes);
    }

    @Resource
    private UpstreamAssetImportServiceImpl assetImports;

    @Resource
    private UpstreamAnalysisServiceImpl upstreamAnalysis;

    @Resource
    private UpstreamImportMapper upstreamImportMapper;

    @Resource
    private AiProviderMapper aiProviderMapper;

    @Resource
    private AdminAccountMapper adminAccountMapper;

    @Resource
    private AiProviderServiceImpl aiProviderService;

    @Resource
    private AiDraftService aiDraftService;

    @DynamicPropertySource
    static void configureStorage(DynamicPropertyRegistry registry) {
        registry.add("platform.upstream.workflow-runner.enabled", () -> false);
        registry.add("SPK_WEBHOOK_ALLOWED_HOSTS", () -> "smtp.fixture.example");
        registry.add("SPK_WEBHOOK_MASTER_KEY", () -> "d".repeat(64));
        registry.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + directory.resolve("test.db"));
        registry.add("platform.storage", () ->
            directory.resolve("artifacts").toString());
        registry.add("platform.local-build.state-directory", () ->
            directory.resolve("acceptance").toString());
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            directory.resolve("dependency-archives").toString());
        registry.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            directory.resolve("image-archives").toString());
    }

    @Test
    void validatesWorkerPreflightAndExposesTheMostRecentResultToAdministrators() throws Exception {
        String workerPath = "/api/worker/builds/preflight";
        String inbox = "/api/admin/builds/environment";
        String password = "0123456789abcdef".repeat(4);
        MockHttpSession session = login();
        mvc.perform(get(inbox)).andExpect(status().isUnauthorized());
        mvc.perform(get(inbox).with(httpBasic("spk-worker", password))).andExpect(status().isUnauthorized());
        mvc.perform(post(workerPath).session(session).param("state", "READY")).andExpect(status().isUnauthorized());
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "DISK_LOW")
                .param("freeBytes", "1024")
                .param("minimumFreeBytes", "2048")).andExpect(status().isOk());
        mvc.perform(get(inbox).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.executor").value("HTTP_WORKER"))
            .andExpect(jsonPath("$.data.state").value("DISK_LOW"))
            .andExpect(jsonPath("$.data.freeBytes").value(1024))
            .andExpect(jsonPath("$.data.minimumFreeBytes").value(2048))
            .andExpect(jsonPath("$.data.checkedAt").isNumber())
            .andExpect(jsonPath("$.data.stale").value(false));
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "READY")
                .param("freeBytes", "1")
                .param("minimumFreeBytes", "2048"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040040"));
        mvc.perform(get(inbox).session(session)).andExpect(jsonPath("$.data.state").value("DISK_LOW"));
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "MEMORY_LOW")
                .param("availableMemoryBytes", "512")
                .param("minimumAvailableMemoryBytes", "2048")).andExpect(status().isOk());
        mvc.perform(get(inbox).session(session))
            .andExpect(jsonPath("$.data.state").value("MEMORY_LOW"))
            .andExpect(jsonPath("$.data.availableMemoryBytes").value(512))
            .andExpect(jsonPath("$.data.minimumAvailableMemoryBytes").value(2048));
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "READY")
                .param("availableMemoryBytes", "512")
                .param("minimumAvailableMemoryBytes", "2048"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040040"));
        mvc.perform(get(inbox).session(session)).andExpect(jsonPath("$.data.state").value("MEMORY_LOW"));
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "READY")
                .param("freeBytes", "4096")
                .param("minimumFreeBytes", "2048")
                .param("availableMemoryBytes", "2048")
                .param("minimumAvailableMemoryBytes", "2048")).andExpect(status().isOk());
        mvc.perform(get(inbox).session(session))
            .andExpect(jsonPath("$.data.state").value("READY"))
            .andExpect(jsonPath("$.data.availableMemoryBytes").value(2048));
        mvc.perform(post(workerPath)
                .with(httpBasic("spk-worker", password))
                .param("state", "READY")
                .param("freeBytes", "4096")
                .param("minimumFreeBytes", "2048")).andExpect(status().isOk());
        mvc.perform(get(inbox).session(session))
            .andExpect(jsonPath("$.data.state").value("READY"))
            .andExpect(jsonPath("$.data.availableMemoryBytes").isEmpty());
    }

    @Test
    @Transactional
    void workerResourceReportsRequireAnOwnedLeaseAndExposeOnlyValidatedMeasurements() throws Exception {
        String worker = "/api/worker/builds";
        String path = "/api/admin/builds/workers";
        String task = "sample-resource-fixture";
        String east = "a".repeat(64);
        String west = "b".repeat(64);
        String host = "c".repeat(64);
        MockHttpSession admin = login();
        ObjectNode resources = objectMapper
            .createObjectNode()
            .put("hostId", host)
            .put("os", "macos")
            .put("memoryBytes", 17179869184L)
            .put("availableBytes", 12345678900L)
            .put("cpuCores", 8)
            .put("cpuPercent", 32)
            .put("dockerCpuPercent", 10);
        mvc.perform(post(worker + "/preflight")
                .with(httpBasic("worker-east", east))
                .param("state", "READY")
                .param("resources", resources.toString())).andExpect(status().isOk());
        mvc.perform(post(worker + "/preflight")
                .with(httpBasic("worker-east", east))
                .param("state", "READY")
                .param("resources",
                    resources.deepCopy().put("cpuPercent", 105).toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040040"));
        mvc.perform(get(path).with(httpBasic("worker-east", east))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/builds/environment").session(admin)).andExpect(jsonPath("$.data.resources.cpuPercent").value(32));
        insertQueuedLocalTask(task);
        MvcResult claim = mvc
            .perform(post(worker + "/claim")
                    .with(httpBasic("worker-east", east))
                    .param("heartbeat", "true")
                    .param("executionVersion", "1")
                    .param("buildLimit", "900")
                    .param("builderLimit", "8")
                    .param("clientLimit", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(task))
            .andReturn();
        String lease = JsonPath.read(claim.getResponse().getContentAsString(),
            "$.data.leaseId");
        String heartbeat = worker + "/" + task + "/heartbeat";
        resources
            .put("taskCpuMillis", 1800)
            .put("taskMemoryBytes", 123456L)
            .put("cpuPercent", 53);
        mvc.perform(post(heartbeat)
                .with(httpBasic("worker-west", west))
                .param("leaseId", lease)
                .param("resources", resources.toString())).andExpect(status().isConflict());
        mvc.perform(get("/api/admin/builds/environment").session(admin)).andExpect(jsonPath("$.data.resources.cpuPercent").value(32));
        mvc.perform(post(heartbeat)
                .with(httpBasic("worker-east", east))
                .param("leaseId", lease)
                .param("resources", resources.toString())).andExpect(status().isOk());
        mvc.perform(get(path).session(admin))
            .andExpect(jsonPath("$.data[?(@.name=='worker-east')].check.resources.taskCpuMillis").value(contains(1800)))
            .andExpect(jsonPath("$.data[?(@.name=='worker-east')].builderGiB").value(contains(8)));
        assertEquals(1800,
            jdbcTemplate.queryForObject("SELECT peak_cpu FROM spk_build_reservations WHERE attempt_id=?",
                Integer.class,
                lease));
        mvc.perform(post(worker + "/preflight")
                .with(httpBasic("worker-east", east))
                .param("state", "READY")).andExpect(status().isOk());
    }

    @Test
    @Transactional
    void resourceSchedulingSettingsValidateAndSurviveLegacyEditsAndHistory() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/platform/settings/automation";
        ObjectNode legacy = objectMapper.valueToTree(workerPolicies.automation());
        legacy.remove(List.of("resourceScheduling",
                "maxBuildsPerHost",
                "cpuPressurePercent",
                "memoryHeadroomMiB",
                "dockerHeadroomMiB"));
        AutomationSettings defaults = objectMapper.treeToValue(legacy,
            AutomationSettings.class);
        assertFalse(defaults.resourceScheduling());
        assertEquals(2, defaults.maxBuildsPerHost());
        assertEquals(85, defaults.cpuPressurePercent());
        assertEquals(2048, defaults.memoryHeadroomMiB());
        assertEquals(1024, defaults.dockerHeadroomMiB());
        ObjectNode next = legacy
            .deepCopy()
            .put("resourceScheduling", true)
            .put("maxBuildsPerHost", 3)
            .put("cpuPressurePercent", 71)
            .put("memoryHeadroomMiB", 3072)
            .put("dockerHeadroomMiB", 512);
        for (String key : List.of("maxBuildsPerHost",
            "cpuPressurePercent",
            "memoryHeadroomMiB",
            "dockerHeadroomMiB")) {
            for (int invalid : List.of(0, 65537)) {
                mvc.perform(policyUpdate(path,
                        session,
                        token,
                        next.deepCopy().put(key, invalid).toString())).andExpect(status().isBadRequest());
            }
        }
        mvc.perform(policyUpdate(path, session, token, next.toString())).andExpect(status().isOk());
        long savedRevision = defaults.revision() + 1;
        mvc.perform(policyUpdate(path,
                session,
                token,
                legacy.put("revision", savedRevision).toString())).andExpect(status().isOk());
        for (String route : List.of(path,
            path + "/" + savedRevision,
            path + "/" + (savedRevision + 1))) {
            mvc.perform(get(route).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resourceScheduling").value(true))
                .andExpect(jsonPath("$.data.maxBuildsPerHost").value(3))
                .andExpect(jsonPath("$.data.cpuPressurePercent").value(71))
                .andExpect(jsonPath("$.data.memoryHeadroomMiB").value(3072))
                .andExpect(jsonPath("$.data.dockerHeadroomMiB").value(512));
        }
    }

    @Test
    @Transactional
    void bindsBuildAndImageLeasesToTheRegisteredWorker() throws Exception {
        String route = "/api/worker/builds";
        String id = UUID.randomUUID().toString();
        String image =
            "registry.example.test/remote-fixture@sha256:" + "a".repeat(64);
        String east = "a".repeat(64);
        String west = "b".repeat(64);
        GitCredentialDto credential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "remote-worker-git",
                "https://github.com",
                "git",
                true),
            "isolated-git-test-secret");
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at, git_credential_id)
            VALUES (?, 'remote-worker-fixture', 'https://github.com/project/source.git', 'BRANCH', 'main',
                ?, ?, 'QUEUED', ?, ?)
            """,
            id,
            "1".repeat(40),
            image,
            Instant.now().minusSeconds(120).toString(),
            credential.id());

        mvc.perform(post(route + "/claim").with(httpBasic("unknown-worker", east))).andExpect(status().isUnauthorized());
        mvc.perform(post(route + "/claim").with(httpBasic("worker-west", east))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/builds").with(httpBasic("worker-east", east))).andExpect(status().isUnauthorized());
        MvcResult claimed = mvc
            .perform(post(route + "/claim")
                    .param("httpsGit", "true")
                    .param("heartbeat", "true")
                    .with(httpBasic("worker-east", east)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(id))
            .andReturn();
        String lease = JsonPath.read(claimed.getResponse().getContentAsString(),
            "$.data.leaseId");
        assertEquals(lease, UUID.fromString(lease).toString());
        for (String operation : List.of("heartbeat", "git-access", "finish")) {
            String endpoint = route + "/" + id + "/" + operation;
            mvc.perform(post(endpoint)
                    .param("leaseId", lease)
                    .with(httpBasic("worker-west", west))).andExpect(status().isConflict());
            mvc.perform(post(endpoint)
                    .param("leaseId", "worker-east~" + lease)
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4)))).andExpect(status().isConflict());
        }
        mvc.perform(post(route + "/" + id + "/heartbeat")
                .param("leaseId", lease)
                .param("phase", "fetch-source")
                .param("logTail", "retrieving source")
                .with(httpBasic("worker-east", east))).andExpect(status().isOk());
        MockHttpSession admin = login();
        mvc.perform(get("/api/admin/builds/" + id + "/progress").session(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.phase").value("fetch-source"))
            .andExpect(jsonPath("$.data.logTail").value("retrieving source"))
            .andExpect(jsonPath("$.data.claim.claimedAt").isNumber())
            .andExpect(jsonPath("$.data.claim.queueMillis").isNumber());
        mvc.perform(post(route + "/" + id + "/heartbeat")
                .param("leaseId", lease)
                .param("phase", "fetch-source")
                .param("logTail", "a".repeat(16385))
                .with(httpBasic("worker-east", east))).andExpect(status().isBadRequest());
        mvc.perform(post(route + "/" + id + "/git-access")
                .param("leaseId", lease)
                .with(httpBasic("worker-east", east)))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.secret").value("isolated-git-test-secret"));
        mvc.perform(post(route + "/" + id + "/finish")
                .param("leaseId", lease)
                .with(httpBasic("worker-east", east)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("FAILED"));
        mvc.perform(post(route + "/" + id + "/finish")
                .param("leaseId", lease)
                .with(httpBasic("worker-west", west))).andExpect(status().isConflict());

        String imageId = buildImages.enqueue(image).id();
        String imageRoute = route + "/image-preparations";
        MvcResult imageClaim = mvc
            .perform(post(imageRoute + "/claim").with(httpBasic("worker-west", west)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(imageId))
            .andReturn();
        String imageLease = JsonPath.read(imageClaim.getResponse().getContentAsString(),
            "$.data.leaseId");
        String imageFinish = imageRoute + "/" + imageId + "/finish";
        mvc.perform(post(imageFinish)
                .param("leaseId", imageLease)
                .param("failure", "PULL_FAILED")
                .with(httpBasic("worker-east", east))).andExpect(status().isConflict());
        mvc.perform(post(imageFinish)
                .param("leaseId", imageLease)
                .param("failure", "PULL_FAILED")
                .with(httpBasic("worker-west", west))).andExpect(status().isOk());
    }

    @Test
    @Transactional
    void acceptsOfflineImageOnlyForArchiveCapableWorkers() throws Exception {
        Path root = Files.createDirectory(directory.resolve("image-archives"));
        String digest = "e".repeat(64);
        String id = "sha256:" + digest;
        String upload = "/api/admin/build-images/offline";
        String claim = "/api/worker/builds/image-preparations/claim";
        String password = "0123456789abcdef".repeat(4);
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        byte[] bytes = new byte[1024];
        try {
            mvc.perform(post(upload)
                    .contentType("application/x-tar")
                    .header("X-Build-Image-Id", id)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .content(bytes)).andExpect(status().isUnauthorized());
            mvc.perform(post(upload)
                    .session(session)
                    .contentType("application/x-tar")
                    .header("X-Build-Image-Id", id)
                    .content(bytes)).andExpect(status().isForbidden());
            mvc.perform(authenticatedPost(upload, session, token)
                    .contentType("application/x-tar")
                    .header("X-Build-Image-Id", "sha256:invalid")
                    .content(bytes))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040036"));
            mvc.perform(authenticatedPost(upload, session, token)
                    .contentType("application/x-tar")
                    .header("X-Build-Image-Id", id)
                    .content(bytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").value(id))
                .andExpect(jsonPath("$.data.state").value("QUEUED"));
            assertTrue(Files.isRegularFile(root.resolve(digest + ".tar")));
            mvc.perform(post(claim).with(httpBasic("spk-worker", password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(post(claim)
                    .param("offlineImages", "true")
                    .with(httpBasic("spk-worker", password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").value(id))
                .andExpect(jsonPath("$.data.leaseId").isNotEmpty());
        } finally {
            Files.deleteIfExists(root.resolve(digest + ".tar"));
            Files.deleteIfExists(root);
        }
    }

    @Test
    void importsDependencyArchiveByDigestForAdministrator() throws Exception {
        String path = "/api/admin/build-dependencies";
        Path archives = Files.createDirectory(directory.resolve("dependency-archives"));
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes);
            TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            entry(tar,
                "./input.txt",
                "fixed dependency".getBytes(StandardCharsets.UTF_8));
        }
        byte[] archive = bytes.toByteArray();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
        try {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.archives").isEmpty())
                .andExpect(jsonPath("$.data.mirrors").isEmpty())
                .andExpect(jsonPath("$.data.proxyEnabled").value(false));
            String mirror = path + "/fetch";
            mvc.perform(authenticatedPost(mirror, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper
                            .createObjectNode()
                            .put("url",
                                "https://mirror.example/archives/cache.tar.gz")
                            .toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040027"));
            mvc.perform(authenticatedPost(mirror, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper
                            .createObjectNode()
                            .put("url",
                                "https://mirror.example/archives/cache.tar.gz")
                            .put("sha256", digest)
                            .toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040033"));
            mvc.perform(post(path)
                    .session(session)
                    .contentType("application/gzip")
                    .content(archive)).andExpect(status().isForbidden());
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType("application/gzip")
                    .content(archive)
                    .header("X-Dependency-SHA256", "b".repeat(64)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040029"));
            byte[] invalid = archive.clone();
            invalid[invalid.length - 8] ^= 1;
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType("application/gzip")
                    .content(invalid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040027"));
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(authenticatedPost(path, session, token)
                        .contentType("application/gzip")
                        .content(archive)
                        .header("X-Dependency-SHA256", digest))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.sha256").value(digest))
                    .andExpect(jsonPath("$.data.size").value(archive.length));
            }
            mvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.archives.length()").value(1))
                .andExpect(jsonPath("$.data.archives[0].sha256").value(digest));
            try (Stream<Path> files = Files.list(archives)) {
                assertEquals(List.of(digest + ".tar.gz"),
                    files
                        .map(filePath -> filePath.getFileName().toString())
                        .toList());
            }
        } finally {
            Files.deleteIfExists(archives.resolve(digest + ".tar.gz"));
            Files.deleteIfExists(archives);
        }
    }

    @Test
    void filtersAndCountsTheFullBuildHistory() throws Exception {
        String project = "history-matrix-fixture";
        String other = "history-matrix-other";
        String repository = "https://github.com/example/history-fixture";
        String path = "/api/admin/builds/history";
        String insert = """
        INSERT INTO spk_build_tasks
            (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at, lease_until)
        VALUES (?, ?, ?, 'BRANCH', 'main', ?, ?, ?, ?, ?)
        """;
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
                    for (int index = 0; index < 52; index++) {
                        jdbcTemplate.update(insert,
                            project + "-" + index,
                            project,
                            repository,
                            "a".repeat(40),
                            "sha256:" + "a".repeat(64),
                            index == 0 ? "FAILED" : "SUCCEEDED",
                            Instant.ofEpochSecond(1_700_000_000L + index).toString(),
                            null);
                    }
                    jdbcTemplate.update(insert,
                        project + "-expired",
                        project,
                        repository,
                        "a".repeat(40),
                        "sha256:" + "a".repeat(64),
                        "RUNNING",
                        "2023-11-14T00:00:00Z",
                        1L);
                    jdbcTemplate.update(insert,
                        other + "-queued",
                        other,
                        repository,
                        "b".repeat(40),
                        "sha256:" + "a".repeat(64),
                        "QUEUED",
                        "2024-01-01T00:00:00Z",
                        null);
                });
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            MockHttpSession session = login();
            mvc.perform(get(path).session(session).param("projectId", project))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(50))
                .andExpect(jsonPath("$.data.total").value(53))
                .andExpect(jsonPath("$.data.stateCounts[?(@.state == 'SUCCEEDED')].count").value(contains(51)))
                .andExpect(jsonPath("$.data.stateCounts[?(@.state == 'TIMED_OUT')].count").value(contains(1)))
                .andExpect(jsonPath("$.data.stateCounts[?(@.state == 'QUEUED')]").isEmpty())
                .andExpect(jsonPath("$.data.projects[?(@.id == '" + project + "')].name").value(contains(repository)));
            mvc.perform(get(path)
                    .session(session)
                    .param("projectId", project)
                    .param("page", "9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(3));
            mvc.perform(get(path)
                    .session(session)
                    .param("projectId", project)
                    .param("state", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(project + "-0"))
                .andExpect(jsonPath("$.data.stateCounts[?(@.state == 'SUCCEEDED')].count").value(contains(51)));
            mvc.perform(get(path)
                    .session(session)
                    .param("projectId", project)
                    .param("state", "TIMED_OUT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(project + "-expired"))
                .andExpect(jsonPath("$.data.items[0].state").value("TIMED_OUT"));
            mvc.perform(get(path).session(session).param("state", "UNSUPPORTED"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040023"));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE project_id IN (?, ?)",
                project,
                other);
        }
    }

    @Test
    void listsInfoParametersForAdministratorsOnly() throws Exception {
        String path = "/api/admin/builds/info-parameters";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("ordinary").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(path).session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.length()").value(greaterThanOrEqualTo(24)))
            .andExpect(jsonPath("$.data[0].key").value("package"))
            .andExpect(jsonPath("$.data[0].label").value("套件 ID"))
            .andExpect(jsonPath("$.data[0].description").isNotEmpty())
            .andExpect(jsonPath("$.data[0].example").value("ExampleService"))
            .andExpect(jsonPath("$.data[0].category").value("基础信息"))
            .andExpect(jsonPath("$.data[0].sortOrder").doesNotExist())
            .andExpect(jsonPath("$.data[?(@.key == 'changelog')].label").value(contains("更新日志")))
            .andExpect(jsonPath("$.data[?(@.key == 'dsmuidir')].example").value(contains("ui")));
    }

    @Test
    @Transactional
    void reseedingInfoParametersAddsMissingFieldsAndKeepsEdits() throws Exception {
        jdbcTemplate.update("UPDATE spk_build_info_parameters SET description = ?, sort_order = 1 WHERE parameter_key = 'adminport'",
            "已调整的端口说明");
        jdbcTemplate.update("DELETE FROM spk_build_info_parameters WHERE parameter_key = 'version'");
        ResourceDatabasePopulator schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
        schema.execute(jdbcTemplate.getDataSource());
        mvc.perform(get("/api/admin/builds/info-parameters").session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].key").value("adminport"))
            .andExpect(jsonPath("$.data[0].description").value("已调整的端口说明"))
            .andExpect(jsonPath("$.data[?(@.key == 'version')].label").value(contains("套件版本")));
    }

    @Test
    void storesChineseCommentsForEverySqliteTableAndColumn() {
        assertEquals(0,
            jdbcTemplate.queryForObject("""
                WITH expected(table_name, column_name) AS (
                    SELECT name, '' FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%'
                    UNION ALL
                    SELECT tables.name, columns.name
                    FROM sqlite_schema tables, pragma_table_xinfo(tables.name) columns
                    WHERE tables.type = 'table' AND tables.name NOT LIKE 'sqlite_%'
                )
                SELECT count(*) FROM expected
                LEFT JOIN spk_schema_comments USING (table_name, column_name)
                WHERE description IS NULL OR description NOT GLOB '*[一-龥]*'
                """,
                Integer.class));
        assertEquals("安装包文件大小（字节）",
            jdbcTemplate.queryForObject("""
                SELECT description FROM spk_schema_comments
                WHERE table_name = 'spk_artifacts' AND column_name = 'size_bytes'
                """,
                String.class));
    }

    @Test
    void sqliteReadersUseSnapshotsWhileWritesWaitForTheLatestState() throws Exception {
        assertEquals("wal",
            jdbcTemplate.queryForObject("PRAGMA journal_mode", String.class));
        assertEquals(5000,
            jdbcTemplate.queryForObject("PRAGMA busy_timeout", Integer.class));
        jdbcTemplate.execute("CREATE TABLE connection_pool_probe (value INTEGER NOT NULL)");
        jdbcTemplate.update("INSERT INTO connection_pool_probe VALUES (0)");
        TransactionTemplate write = new TransactionTemplate(transactionManager);
        TransactionTemplate read = new TransactionTemplate(transactionManager);
        read.setReadOnly(true);
        CountDownLatch writerHasUpdated = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(3)) {
            Future<?> writer = threads.submit(() ->
                write.executeWithoutResult(status -> {
                    jdbcTemplate.update("UPDATE connection_pool_probe SET value = 1");
                    writerHasUpdated.countDown();
                    awaitPoolProbe(releaseWriter);
                }));
            Future<Integer> nextWriter;
            try {
                assertTrue(writerHasUpdated.await(2, TimeUnit.SECONDS));
                CountDownLatch nextWriterStarting = new CountDownLatch(1);
                nextWriter = threads.submit(() -> {
                    nextWriterStarting.countDown();
                    return write.execute(status -> {
                        int value = jdbcTemplate.queryForObject("SELECT value FROM connection_pool_probe",
                            Integer.class);
                        jdbcTemplate.update("UPDATE connection_pool_probe SET value = ?",
                            value + 1);
                        return value;
                    });
                });
                assertTrue(nextWriterStarting.await(2, TimeUnit.SECONDS));
                Future<Integer> reader = threads.submit(() ->
                    read.execute(status ->
                        jdbcTemplate.queryForObject("SELECT value FROM connection_pool_probe",
                            Integer.class)));
                assertEquals(0, reader.get(2, TimeUnit.SECONDS));
            } finally {
                releaseWriter.countDown();
            }
            writer.get(3, TimeUnit.SECONDS);
            assertEquals(1, nextWriter.get(3, TimeUnit.SECONDS));
            assertEquals(2,
                jdbcTemplate.queryForObject("SELECT value FROM connection_pool_probe",
                    Integer.class));
        } finally {
            jdbcTemplate.execute("DROP TABLE connection_pool_probe");
        }
    }

    private static void awaitPoolProbe(CountDownLatch latch) {
        try {
            assertTrue(latch.await(4, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    @Test
    void rejectsResultIfLeaseExpiresWhilePackageIsStaged() throws Exception {
        String id = "lease-expires-during-upload";
        insertLeasedTask(id);
        MockMultipartFile upload = new MockMultipartFile("file",
            spk("1.0-1", id)) {
            @Override
            public void transferTo(Path target) throws IOException {
                super.transferTo(target);
                jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until = 0 WHERE id = ?",
                    id);
            }
        };
        try {
            assertThrows(BuildException.class, () ->
                buildTaskService.finish(id,
                    "lease",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    upload));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE package_id = ?",
                    Integer.class,
                    id));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id = ?", id);
        }
    }

    @Test
    void rollsBackArtifactFileIfTaskAssociationFails() throws Exception {
        String id = "failed-artifact-association";
        insertLeasedTask(id);
        jdbcTemplate.execute("""
            CREATE TRIGGER reject_test_artifact BEFORE UPDATE OF artifact_id ON spk_build_tasks
            WHEN NEW.id = 'failed-artifact-association'
            BEGIN SELECT RAISE(ABORT, 'test: artifact association refused'); END
            """);
        Path storage = directory.resolve("artifacts");
        List<Path> original;
        try (Stream<Path> files = Files.list(storage)) {
            original = files.sorted().toList();
        }
        try {
            MockMultipartFile upload = new MockMultipartFile("file",
                spk("1.0-1", id));
            assertThrows(DataAccessException.class, () ->
                buildTaskService.finish(id,
                    "lease",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    upload));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE package_id = ?",
                    Integer.class,
                    id));
            assertEquals("RUNNING",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id = ?",
                    String.class,
                    id));
            try (Stream<Path> files = Files.list(storage)) {
                assertEquals(original, files.sorted().toList());
            }
        } finally {
            jdbcTemplate.execute("DROP TRIGGER reject_test_artifact");
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id = ?", id);
        }
    }

    @Test
    void groupsPackagesBeforePagingAndShowsOnlyMatchingReviewVersions() throws Exception {
        String suite = "grouped-versions";
        String otherSuite = "grouped-other";
        String insert = """
        INSERT INTO spk_artifacts
            (id, package_id, version, arch, display_name, sha256, size_bytes, state, created_at)
        VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?)
        """;
        try {
            jdbcTemplate.update(insert,
                "grouped-newest",
                suite,
                "1.0-10",
                "geminilake",
                suite,
                "1".repeat(64),
                "APPROVED",
                "2090-01-01T00:00:00Z");
            jdbcTemplate.update(insert,
                "grouped-newest-arm",
                suite,
                "1.0-10",
                "armv8",
                suite,
                "2".repeat(64),
                "DRAFT",
                "2090-01-02T00:00:00Z");
            jdbcTemplate.update(insert,
                "grouped-old",
                suite,
                "1.0-9",
                "geminilake",
                suite,
                "3".repeat(64),
                "DRAFT",
                "2090-01-03T00:00:00Z");
            jdbcTemplate.update(insert,
                "grouped-neighbor",
                otherSuite,
                "1.0-1",
                "geminilake",
                otherSuite,
                "4".repeat(64),
                "DRAFT",
                "2090-01-01T00:00:00Z");
            jdbcTemplate.update(insert,
                "grouped-archived",
                "archived-only-fixture",
                "1.0-1",
                "geminilake",
                "Archived",
                "5".repeat(64),
                "ARCHIVED",
                "2089-01-01T00:00:00Z");
            MockHttpSession session = login();
            mvc.perform(get("/api/admin/packages/package-ids")).andExpect(status().isUnauthorized());
            List<String> suggestions = JsonPath.read(mvc
                    .perform(get("/api/admin/packages/package-ids").session(session))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(),
                "$.data");
            assertEquals(1, suggestions.stream().filter(suite::equals).count());
            assertTrue(suggestions.contains(otherSuite));
            assertFalse(suggestions.contains("archived-only-fixture"));
            String page = "/api/admin/packages/page";
            jdbcTemplate.update("UPDATE spk_artifacts SET manual_upload = 1 WHERE id = ?",
                "grouped-old");
            mvc.perform(get(page)
                    .session(session)
                    .param("keyword", suite)
                    .param("manual", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value("grouped-old"));
            mvc.perform(get(page)
                    .session(session)
                    .param("keyword", suite)
                    .param("grouped", "true")
                    .param("queue", "review")
                    .param("state", "DRAFT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].version").value("1.0-10"));
            mvc.perform(get(page)
                    .session(session)
                    .param("grouped", "true")
                    .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].version").value("1.0-10"))
                .andExpect(jsonPath("$.data.versionCounts['" + suite + "']").value(2));
            mvc.perform(get(page)
                    .session(session)
                    .param("grouped", "true")
                    .param("pageSize", "1")
                    .param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].package_id").value(otherSuite));
            mvc.perform(get(page)
                    .session(session)
                    .param("packageId", suite)
                    .param("queue", "pending"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items[2].version").value("1.0-9"));
            mvc.perform(get(page)
                    .session(session)
                    .param("packageId", suite)
                    .param("queue", "publish"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value("grouped-newest"));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE package_id IN (?, ?, ?)",
                suite,
                otherSuite,
                "archived-only-fixture");
        }
    }

    @Test
    void listsSavedMetadataAndFiltersReviewQueueWithoutReadingTheFile() throws Exception {
        String name = "saved-package-metadata";
        SpkArtifactDto original = packageStore.upload(new MockMultipartFile("file", spk("1.0-1", name)));
        Path file = directory
            .resolve("artifacts")
            .resolve(original.getId() + ".spk");
        Path relocated = directory.resolve("metadata-test.spk");
        Files.move(file, relocated);
        try {
            MockHttpSession session = login();
            mvc.perform(get("/api/admin/packages/page")
                    .session(session)
                    .param("pageSize", "1")
                    .param("queue", "review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(original.getId()))
                .andExpect(jsonPath("$.data.items[0].description").value("用于群晖验收"))
                .andExpect(jsonPath("$.data.items[0].maintainer").value("SPK Platform"))
                .andExpect(jsonPath("$.data.items[0].sources[0]").value("MANUAL"));
            mvc.perform(get("/api/admin/packages/versions")
                    .session(session)
                    .param("packageId", name))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(original.getId()));
            mvc.perform(get("/api/admin/packages/" + original.getId() + "/compatibility").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.minimumDsm").value("7.0-40000"));
        } finally {
            Files.deleteIfExists(relocated);
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id = ?",
                original.getId());
        }
    }

    @Test
    void rejectsPublicationIfFileChangesAfterVerification() throws Exception {
        String name = "file-changed-after-verification";
        SpkArtifactDto original = packageStore.upload(new MockMultipartFile("file", spk("1.0-1", name)));
        try {
            packageStore.state(original.getId(), "APPROVED", "test");
            SpkFileVerification verification = packageStore.verifyFile(original.getId());
            Files.writeString(verification.file(), "changed");
            assertThrows(ArtifactException.class, () ->
                packageStore.publish(verification, "test"));
            assertEquals("APPROVED",
                packageStore.find(original.getId(), false).getState());
        } finally {
            Files.deleteIfExists(directory
                    .resolve("artifacts")
                    .resolve(original.getId() + ".spk"));
            jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id = ?",
                original.getId());
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id = ?",
                original.getId());
        }
    }

    @Resource
    private PlatformSettingsService workerPolicies;

    @Test
    @Transactional
    void limitsConcurrentLeasesByWorkerAndSharedCapacity() throws Exception {
        for (String task : List.of("slot-a", "slot-b", "slot-c"))
            insertQueuedLocalTask(task);
        long now = System.currentTimeMillis();
        assertEquals(1,
            buildTasks.claimQueued("slot-a",
                WorkerLease.issue("worker-east"),
                now + 90000,
                now,
                1));
        assertEquals(0,
            buildTasks.claimQueued("slot-b",
                WorkerLease.issue("worker-west"),
                now + 90000,
                now,
                1));
        assertEquals(0,
            buildTasks.claimQueued("slot-b",
                WorkerLease.issue("worker-east"),
                now + 90000,
                now,
                2));
        assertEquals(1,
            buildTasks.claimQueued("slot-b",
                WorkerLease.issue("worker-west"),
                now + 90000,
                now,
                2));
        assertEquals(0,
            buildTasks.claimQueued("slot-c",
                WorkerLease.issue(WorkerLease.LOCAL_ACCOUNT),
                now + 90000,
                now,
                2));
        assertEquals(1,
            buildTasks.claimQueued("slot-c",
                WorkerLease.issue("worker-east"),
                now + 150000,
                now + 90001,
                2));
        ObjectNode before = objectMapper.valueToTree(workerPolicies.automation());
        before.remove("maxConcurrentBuilds");
        assertEquals(1,
            objectMapper
                .treeToValue(before, AutomationSettings.class)
                .maxConcurrentBuilds());
    }

    @Test
    @Transactional
    void authenticatedLogStreamSendsOnlyItsOwnIncrementalTail() throws Exception {
        String id = "stream-test";
        insertQueuedLocalTask(id);
        String endpoint = "/api/admin/builds/" + id + "/events";
        mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
        MvcResult stream = mvc
            .perform(get(endpoint).session(login()))
            .andExpect(status().isOk())
            .andReturn();
        assertTrue(stream.getRequest().isAsyncStarted());
        logStream.publish("other", "claimed", "unrelated", false);
        logStream.publish(id, "fetch-source", "first", false);
        awaitLogText(stream, "first");
        logStream.publish(id, "fetch-source", "first line", false);
        awaitLogText(stream, "\"text\":\" line\"");
        logStream.publish(id, "build", "rotated", false);
        awaitLogText(stream, "rotated");
        logStream.publish(id, null, null, true);
        stream.getAsyncResult(3000);
        String output = stream.getResponse().getContentAsString();
        assertTrue(output.contains("\"append\":true"));
        assertTrue(output.contains("\"done\":true"));
        assertFalse(output.contains("unrelated"));
        assertFalse(output.contains("first line"));
    }

    private void awaitLogText(MvcResult stream, String value) throws Exception {
        for (int i = 0; i < 150; i++) {
            if (stream.getResponse().getContentAsString().contains(value)) return;
            Thread.sleep(20);
        }
        assertTrue(stream.getResponse().getContentAsString().contains(value));
    }

    @Test
    void oneLeaseWinsAndLocalAndHttpReceiveTheSameConfiguredBudget() throws Exception {
        AutomationSettings previous = workerPolicies.automation();
        ObjectNode next = objectMapper.valueToTree(previous);
        ((ObjectNode) next.path("runtime"))
            .put("buildSeconds", 750)
            .put("clientGiB", 2)
            .put("builderGiB", 4);
        Path root = Files.createTempDirectory(directory, "workers-");
        Path tools = Files.createDirectory(root.resolve("tools"));
        Files.writeString(tools.resolve("build-worker.py"),
            """
            set -eu
            exchange="$2"
            printf '%s' '{"executionVersion":1,"buildLimit":900,"clientLimit":2,"builderLimit":4,"snapshotter":"native","controlledNetwork":false}' > "$exchange/capacity.json"
            printf '2' > "$exchange/.ready"
            mv "$exchange/.ready" "$exchange/ready"
            cat > "$(dirname "$0")/observed"
            printf '%s' '{"phaseTrace":["claimed:0","fetch-source:1","attempt-end:25"],"failureStage":"fetch-source"}' > "$exchange/result.json"
            """);
        LocalBuildScheduler executor = localExecutor(root, tools);
        String http = "dual-transport-http";
        String local = "dual-transport-local";
        workerPolicies.saveAutomation(objectMapper.treeToValue(next, AutomationSettings.class),
            "test");
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            insertQueuedLocalTask(http);
            String route = "/api/worker/builds/claim";
            String pass = "0123456789abcdef".repeat(4);
            mvc.perform(post(route)
                    .with(httpBasic("spk-worker", pass))
                    .param("executionVersion", "1")
                    .param("buildLimit", "749")
                    .param("builderLimit", "4")
                    .param("clientLimit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());
            CountDownLatch ready = new CountDownLatch(2);
            List<Future<JsonNode>> jobs = new ArrayList<>();
            for (int n = 0; n < 2; n++) {
                jobs.add(pool.submit(() -> {
                        ready.countDown();
                        assertTrue(ready.await(5, TimeUnit.SECONDS));
                        return objectMapper
                            .readTree(mvc
                                    .perform(post(route)
                                            .with(httpBasic("spk-worker", pass))
                                            .param("heartbeat", "true")
                                            .param("executionVersion", "1")
                                            .param("buildLimit", "900")
                                            .param("builderLimit", "4")
                                            .param("clientLimit", "2"))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsByteArray())
                            .path("data");
                    }));
            }
            JsonNode first = jobs.getFirst().get(15, TimeUnit.SECONDS);
            JsonNode second = jobs.getLast().get(15, TimeUnit.SECONDS);
            assertTrue(first.isObject() ^ second.isObject());
            JsonNode winner = first.isObject() ? first : second;
            assertEquals(http, winner.path("task").path("id").asText());
            assertEquals(750,
                winner.path("executionBudget").path("buildSeconds").asInt());
            assertEquals(2,
                winner.path("executionBudget").path("clientGiB").asInt());
            // 单机只保留一个有效租约，释放测试任务后再由本机适配器领取。
            deleteQueuedLocalTask(http);
            insertQueuedLocalTask(local);
            ReflectionTestUtils.invokeMethod(executor, "runOnce");
            JsonNode observed = objectMapper.readTree(Files.readString(tools.resolve("observed")));
            assertEquals(local, observed.path("task").path("id").asText());
            assertEquals(winner.path("executionBudget"),
                observed.path("executionBudget"));
            assertEquals(winner.path("gitFetchSettings"),
                observed.path("gitFetchSettings"));
            assertEquals(180,
                winner.path("resourceFetchSettings").path("batchSize").asInt());
            assertEquals(winner.path("resourceFetchSettings"),
                observed.path("resourceFetchSettings"));
        } finally {
            executor.stop();
            workerPolicies.saveAutomation(previous.atRevision(previous.revision() + 1),
                "test");
            jdbcTemplate.update("DELETE FROM spk_build_failures WHERE task_id = ?",
                local);
            deleteQueuedLocalTask(local);
            deleteQueuedLocalTask(http);
        }
    }

    @Test
    void localExecutorClaimsAndStoresPackageWithoutWorkerHttp() throws Exception {
        String id = "java-executor-fixture";
        insertQueuedLocalTask(id);
        Path root = Files.createTempDirectory(directory, "local-executor-");
        Path tools = Files.createDirectory(root.resolve("tools"));
        Files.write(tools.resolve("fixture.spk"), spk("1.0-1", id));
        Files.writeString(tools.resolve("build-worker.py"),
            """
            set -eu
            exchange="$2"
            printf '2' > "$exchange/.ready"
            mv "$exchange/.ready" "$exchange/ready"
            task=$(cat)
            printf '%s' "$task" | grep -q '"id":"java-executor-fixture"'
            cp "$(dirname "$0")/fixture.spk" "$exchange/package.spk"
            printf 'local build output' > "$exchange/build.log"
            printf '%s' '{"phaseTrace":["claimed:0","fetch-source:1","build-spk:2","upload-spk:3"]}' > "$exchange/result.json"
            """);
        LocalBuildScheduler executor = localExecutor(root, tools);
        String artifactId = null;
        try {
            ReflectionTestUtils.invokeMethod(executor, "runOnce");
            assertEquals("SUCCEEDED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id = ?",
                    String.class,
                    id));
            artifactId = jdbcTemplate.queryForObject("SELECT artifact_id FROM spk_build_tasks WHERE id = ?",
                String.class,
                id);
            assertNotNull(artifactId);
            assertEquals("DRAFT",
                packageStore.find(artifactId, false).getState());
            BuildTaskDto provenance = buildTaskService
                .findByArtifact(artifactId)
                .getFirst();
            assertNull(provenance.applicationVersion());
            assertEquals("1", provenance.spkRevision());
            assertEquals("local build output",
                buildTaskService.logs(id).getFirst().output());
            assertEquals(List.of("claimed", "fetch-source", "build-spk", "upload-spk"),
                buildTaskService
                    .phases(id)
                    .stream()
                    .map(phase -> phase.stage())
                    .toList());
            try (Stream<Path> files = Files.list(root.resolve("state"))) {
                assertEquals(0, files.count());
            }
        } finally {
            executor.stop();
            deleteQueuedLocalTask(id);
            if (artifactId != null) {
                jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id = ?",
                    artifactId);
                Files.deleteIfExists(directory.resolve("artifacts").resolve(artifactId + ".spk"));
            }
        }
    }

    @Test
    void localExecutorLeavesTaskQueuedWhenBuildToolsAreUnavailable() throws Exception {
        String id = "java-executor-unavailable";
        insertQueuedLocalTask(id);
        Path root = Files.createTempDirectory(directory,
            "local-executor-unavailable-");
        Path tools = Files.createDirectory(root.resolve("tools"));
        Files.writeString(tools.resolve("build-worker.py"), "exit 1\n");
        LocalBuildScheduler executor = localExecutor(root, tools);
        try {
            ReflectionTestUtils.invokeMethod(executor, "runOnce");
            assertEquals("QUEUED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id = ?",
                    String.class,
                    id));
        } finally {
            executor.stop();
            deleteQueuedLocalTask(id);
        }
    }

    @Test
    void localExecutorReportsFailedStageAndLog() throws Exception {
        String id = "java-executor-build-error";
        insertQueuedLocalTask(id);
        Path root = Files.createTempDirectory(directory,
            "local-executor-error-");
        Path tools = Files.createDirectory(root.resolve("tools"));
        Files.writeString(tools.resolve("build-worker.py"),
            """
            set -eu
            exchange="$2"
            printf '2' > "$exchange/.ready"
            mv "$exchange/.ready" "$exchange/ready"
            cat >/dev/null
            printf '%s' '{"build-spk":"build command failed"}' > "$exchange/build-stage-logs.json"
            printf '%s' '{"phaseTrace":["claimed:0","fetch-source:1","build-spk:2","attempt-end:25"],"failureStage":"build-spk"}' > "$exchange/result.json"
            """);
        LocalBuildScheduler executor = localExecutor(root, tools);
        try {
            ReflectionTestUtils.invokeMethod(executor, "runOnce");
            assertEquals("FAILED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id = ?",
                    String.class,
                    id));
            assertEquals("build-spk",
                jdbcTemplate.queryForObject("SELECT failure_stage FROM spk_build_failures WHERE task_id = ?",
                    String.class,
                    id));
            assertEquals("build command failed",
                buildTaskService
                    .logs(id)
                    .getFirst()
                    .phaseOutputs()
                    .get("build-spk"));
            assertEquals("FAILED",
                buildTaskService.phases(id).getLast().state());
            assertEquals(23L,
                buildTaskService.phases(id).getLast().durationMillis());
        } finally {
            executor.stop();
            jdbcTemplate.update("DELETE FROM spk_build_failures WHERE task_id = ?",
                id);
            deleteQueuedLocalTask(id);
        }
    }

    @Test
    void cachesOnlyAllowedPinnedImagesAndTracksTheWorkerResult() throws Exception {
        String admin = "/api/admin/build-images";
        String worker = "/api/worker/builds/image-preparations";
        String password = "0123456789abcdef".repeat(4);
        String image =
            "registry.example.test/test/busybox@sha256:" + "a".repeat(64);
        String actual = "sha256:" + "b".repeat(64);
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        mvc.perform(get(admin)).andExpect(status().isUnauthorized());
        mvc.perform(post(worker + "/claim")).andExpect(status().isUnauthorized());
        for (String invalid : List.of("registry.example.test/test/busybox",
            "different.registry/test/busybox@sha256:" + "a".repeat(64))) {
            mvc.perform(post(admin)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper
                            .createObjectNode()
                            .put("image", invalid)
                            .toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040026"));
        }
        MockHttpServletRequestBuilder enqueue = post(admin)
            .session(session)
            .cookie(token)
            .header("X-XSRF-TOKEN", token.getValue())
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.createObjectNode().put("image", image).toString());
        try {
            MvcResult queued = mvc
                .perform(enqueue)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("QUEUED"))
                .andReturn();
            String id = JsonPath.read(queued.getResponse().getContentAsString(),
                "$.data.id");
            mvc.perform(enqueue)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(id));
            MvcResult claim = mvc
                .perform(post(worker + "/claim").with(httpBasic("spk-worker", password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").value(image))
                .andReturn();
            assertEquals(objectMapper.valueToTree(resourceFetchService.read(null, null).effective()),
                objectMapper
                    .readTree(claim.getResponse().getContentAsByteArray())
                    .path("data")
                    .path("resourceFetchSettings"));
            String lease = JsonPath.read(claim.getResponse().getContentAsString(),
                "$.data.leaseId");
            mvc.perform(post(worker + "/claim").with(httpBasic("spk-worker", password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(post(worker + "/" + id + "/finish")
                    .param("leaseId", "old-lease")
                    .param("actualImageId", actual)
                    .with(httpBasic("spk-worker", password))).andExpect(status().isConflict());
            mvc.perform(post(worker + "/" + id + "/finish")
                    .param("leaseId", lease)
                    .param("actualImageId", actual)
                    .with(httpBasic("spk-worker", password))).andExpect(status().isOk());
            mvc.perform(get(admin).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.registries[0]").value("registry.example.test"))
                .andExpect(jsonPath("$.data.images[0].state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.images[0].actualImageId").value(actual))
                .andExpect(jsonPath("$.data.images[0].leaseId").doesNotExist());
            mvc.perform(enqueue)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(id))
                .andExpect(jsonPath("$.data.state").value("QUEUED"))
                .andExpect(jsonPath("$.data.actualImageId").isEmpty());
            mvc.perform(post(worker + "/claim").with(httpBasic("spk-worker", password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(id));
            jdbcTemplate.update("UPDATE spk_build_image_preparations SET lease_until = 0 WHERE id = ?",
                id);
            mvc.perform(get(admin).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.images[0].state").value("FAILED"))
                .andExpect(jsonPath("$.data.images[0].failure").value("TIMED_OUT"));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_image_preparations WHERE image = ?",
                image);
        }
    }

    @Test
    void localSchedulerUsesTheSameImagePreparationQueue() throws Exception {
        String image =
            "registry.example.test/test/local@sha256:" + "c".repeat(64);
        Path root = Files.createTempDirectory(directory, "local-image-");
        Path tools = Files.createDirectory(root.resolve("tools"));
        Files.writeString(tools.resolve("build-worker.py"),
            """
            set -eu
            exchange="$2"
            printf '2' > "$exchange/ready"
            spec=$(cat)
            printf '%%s' "$spec" > "$(dirname "$0")/image-input"
            case "$spec" in *'"prepareImage":"registry.example.test/test/local@sha256:'*) ;; *) exit 1 ;; esac
            printf '%%s' '{"actualImageId":"sha256:%s"}' > "$exchange/image-result.json"
            """.formatted("d".repeat(64)));
        LocalBuildScheduler executor = localExecutor(root, tools);
        try {
            buildImages.enqueue(image);
            ReflectionTestUtils.invokeMethod(executor, "runOnce");
            JsonNode input = objectMapper.readTree(Files.readString(tools.resolve("image-input")));
            assertEquals(objectMapper.valueToTree(resourceFetchService.read(null, null).effective()),
                input.path("resourceFetchSettings"));
            assertFalse(input.has("leaseId"));
            assertEquals("SUCCEEDED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_image_preparations WHERE image = ?",
                    String.class,
                    image));
        } finally {
            executor.stop();
            jdbcTemplate.update("DELETE FROM spk_build_image_preparations WHERE image = ?",
                image);
        }
    }

    private LocalBuildScheduler localExecutor(Path root,
        Path tools) throws IOException {
        LocalBuildScheduler executor = new LocalBuildScheduler();
        PythonBuildExecutor buildExecutor = new PythonBuildExecutor();
        ReflectionTestUtils.setField(buildExecutor,
            "bindingCatalog",
            bindingCatalog);
        ReflectionTestUtils.setField(buildExecutor,
            "environmentMonitor",
            new BuildEnvironmentMonitor());
        ReflectionTestUtils.setField(executor,
            "monitor",
            new BuildEnvironmentMonitor());
        ReflectionTestUtils.setField(executor, "policies", workerPolicies);
        ReflectionTestUtils.setField(executor, "buildSeconds", 900);
        ReflectionTestUtils.setField(executor, "tasks", buildTaskService);
        ReflectionTestUtils.setField(executor, "images", buildImages);
        ReflectionTestUtils.setField(executor, "buildExecutor", buildExecutor);
        ReflectionTestUtils.setField(buildExecutor,
            "objectMapper",
            objectMapper);
        ReflectionTestUtils.setField(buildExecutor, "toolsDirectory", tools);
        ReflectionTestUtils.setField(buildExecutor,
            "stateDirectory",
            root.resolve("state"));
        ReflectionTestUtils.setField(buildExecutor, "python", "/bin/sh");
        buildExecutor.initialize();
        return executor;
    }

    @Test
    @Transactional
    void expiresOnlyOverdueTasksAndDistinguishesUnacknowledgedLeases() {
        Instant now = Instant.now();
        String waiting = "queue-expiry-waiting";
        String fresh = "queue-expiry-fresh";
        String active = "queue-expiry-active";
        String lost = "queue-expiry-lost";
        String cancelled = "queue-expiry-cancelled";
        insertQueuedLocalTask(waiting);
        insertQueuedLocalTask(fresh);
        insertLeasedTask(active);
        insertLeasedTask(lost);
        insertLeasedTask(cancelled);
        jdbcTemplate.update("UPDATE spk_build_tasks SET queued_at=? WHERE id=?",
            now.minusSeconds(10801).toString(),
            waiting);
        jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until=? WHERE id IN (?, ?)",
            now.toEpochMilli(),
            lost,
            cancelled);
        jdbcTemplate.update("UPDATE spk_build_tasks SET state='CANCELLING' WHERE id=?",
            cancelled);

        buildTasks.expireTasks(now.toEpochMilli(),
            now.minusSeconds(10800).toEpochMilli());

        assertTrue(buildTaskService.expiredInQueue(waiting));
        assertEquals("QUEUED", buildTasks.findSnapshot(fresh).getState());
        assertEquals("RUNNING", buildTasks.findSnapshot(active).getState());
        assertEquals("TIMED_OUT", buildTasks.findSnapshot(lost).getState());
        assertNull(buildTasks.findSnapshot(lost).getHeartbeatAt());
        assertFalse(buildTaskService.expiredInQueue(lost));
        assertEquals("CANCELLED",
            buildTasks.findSnapshot(cancelled).getState());
    }

    private void insertQueuedLocalTask(String id) {
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
            VALUES (?, 'local-fixture', 'https://github.com/example/test', 'BRANCH', 'main', 'sha', 'image', 'QUEUED', ?)
            """,
            id,
            Instant.now().minusSeconds(120).toString());
    }

    private void deleteQueuedLocalTask(String id) {
        jdbcTemplate.update("DELETE FROM spk_build_attempt_phases WHERE task_id = ?",
            id);
        jdbcTemplate.update("DELETE FROM spk_build_attempt_logs WHERE task_id = ?",
            id);
        jdbcTemplate.update("DELETE FROM spk_build_heartbeats WHERE task_id = ?",
            id);
        jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id = ?", id);
    }

    private void insertLeasedTask(String id) {
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at, lease_id, lease_until)
            VALUES (?, 'test', 'https://github.com/example/test', 'BRANCH', 'main', 'sha', 'image', 'RUNNING', ?, 'lease', ?)
            """,
            id,
            Instant.now().toString(),
            Instant.now().plusSeconds(60).toEpochMilli());
    }

    @Test
    void deletesUnpublishedVersionFilesAndAllowsTheSameVersionToBeBuiltAgain() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String name = "delete-unpublished-fixture";
        MockMultipartFile upload = new MockMultipartFile("file",
            spk("1.0-9", name));
        String id = packageStore.upload(upload).getId();
        String task = "delete-package-build";
        insertLeasedTask(task);
        jdbcTemplate.update("UPDATE spk_build_tasks SET state='SUCCEEDED', artifact_id=? WHERE id=?",
            id,
            task);
        String path = "/api/admin/packages/" + id;
        Path file = directory.resolve("artifacts").resolve(id + ".spk");
        Path index = file.resolveSibling(id + ".spk.dsm-v1.json");
        Files.deleteIfExists(index);
        Files.createDirectory(index);
        Path obstruction = Files.writeString(index.resolve("test"),
            "block cleanup");
        String publishedId = null;
        try {
            mvc.perform(delete(path).session(session)).andExpect(status().isForbidden());
            mvc.perform(delete(path)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isInternalServerError());
            assertFalse(Files.exists(file));
            assertEquals("DELETING", packageStore.find(id, false).getState());
            Files.delete(obstruction);
            Files.delete(index);
            Files.writeString(index, "{}");
            mvc.perform(delete(path)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            assertFalse(Files.exists(file));
            assertFalse(Files.exists(index));
            mvc.perform(get(path).session(session)).andExpect(status().isNotFound());
            assertEquals("OUTPUT_DELETED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id=?",
                    String.class,
                    task));
            SpkArtifactDto replaced = packageStore.upload(upload);
            publishedId = replaced.getId();
            assertFalse(id.equals(replaced.getId()));
            packageStore.state(replaced.getId(), "APPROVED", "admin");
            packageStore.state(replaced.getId(), "PUBLISHED", "admin");
            mvc.perform(delete("/api/admin/packages/" + replaced.getId())
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            assertTrue(Files.exists(directory
                        .resolve("artifacts")
                        .resolve(replaced.getId() + ".spk")));
            packageStore.state(replaced.getId(), "UNLISTED", "admin");
            String offlinePath = "/api/admin/packages/" + replaced.getId();
            Path offlineFile = directory
                .resolve("artifacts")
                .resolve(replaced.getId() + ".spk");
            Path offlineIndex = offlineFile.resolveSibling(replaced.getId() + ".spk.dsm-v1.json");
            Files.writeString(offlineIndex, "{}");
            mvc.perform(delete(offlinePath)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            mvc.perform(get(offlinePath).session(session)).andExpect(status().isNotFound());
            assertFalse(Files.exists(offlineFile));
            assertFalse(Files.exists(offlineIndex));
        } finally {
            Files.deleteIfExists(obstruction);
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id=?", task);
            if (publishedId != null) {
                jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id=?",
                    publishedId);
                jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id=?",
                    publishedId);
                Files.deleteIfExists(directory.resolve("artifacts").resolve(publishedId + ".spk"));
                Files.deleteIfExists(directory
                        .resolve("artifacts")
                        .resolve(publishedId + ".spk.dsm-v1.json"));
            }
        }
    }

    @Test
    @Transactional
    void cancelsWorkflowChildrenAndQueuedBuildsWithoutRunningFurtherNodes() throws Exception {
        MockHttpSession administrator = login();
        Cookie token = csrfCookie();
        String project = UUID.randomUUID().toString();
        String parent = UUID.randomUUID().toString();
        String child = UUID.randomUUID().toString();
        String grandchild = UUID.randomUUID().toString();
        String task = UUID.randomUUID().toString();
        createOperationsProject(project);
        seedOperationsBuild(task, project, "QUEUED");
        String steps = """
        [{"id":"check","kind":"APPROVAL","name":"人工确认","value":"WORKFLOW","after":[],
          "settings":{"approval":{"mode":"MANUAL","approver":"assigned-user"}}}]
        """;
        seedOperationsRun(parent, project, steps, "{}", "WAITING", null);
        seedOperationsRun(child,
            project,
            steps,
            "{\"candidate\":{},\"parentRunId\":\"" + parent + "\"}",
            "WAITING",
            task);
        seedOperationsRun(grandchild,
            project,
            steps,
            "{\"candidate\":{},\"parentRunId\":\"" + child + "\"}",
            "QUEUED",
            null);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runtime (run_id, nodes_json) VALUES (?, ?)
            """,
            parent,
            """
            {"check":{"state":"WAITING","attempts":1,"log":["2026-12-08T17:00:00Z 等待审批"]}}
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_notification_deliveries
                (id,run_id,event_type,connection,payload,state,attempts,available_at,updated_at)
            VALUES (?,?,'WAITING_APPROVAL','fixture','{}','QUEUED',0,1,1)
            """,
            "cancel-notification",
            parent);
        String path =
            "/api/admin/upstream/projects/" +
            project +
            "/workflow/runs/" +
            parent;
        mvc.perform(authenticatedPost(path + "/cancel", administrator, token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("CANCELLING"));
        mvc.perform(get("/api/account/workflow-approvals")
                .with(user("assigned-user").roles("USER"))
                .param("keyword", parent))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        assertEquals("CANCELLED",
            jdbcTemplate.queryForObject("SELECT state FROM upstream_workflow_notification_deliveries WHERE run_id=?",
                String.class,
                parent));
        for (int index = 0; index < 3; index++) workflowService.executeNext();
        assertEquals("CANCELLED",
            workflowService.readRun(project, child).state());
        assertEquals("CANCELLED",
            workflowService.readRun(project, grandchild).state());
        assertEquals("CANCELLED",
            jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id=?",
                String.class,
                task));
        mvc.perform(authenticatedPost(path + "/cancel", administrator, token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("CANCELLED"))
            .andExpect(jsonPath("$.data.nodes[0].state").value("SKIPPED"))
            .andExpect(jsonPath("$.data.nodes[0].log[0]").value("2026-12-08T17:00:00Z 等待审批"));
        mvc.perform(get("/api/admin/workflow-runs")
                .session(administrator)
                .param("projectId", project)
                .param("state", "CANCELLED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].run.state").value("CANCELLED"));
    }

    @Test
    @Transactional
    void cancellationWaitsForRunningWorkerAndPreservesSharedBuilds() throws Exception {
        String project = UUID.randomUUID().toString();
        String running = UUID.randomUUID().toString();
        String shared = UUID.randomUUID().toString();
        String survivor = UUID.randomUUID().toString();
        String runningBuild = UUID.randomUUID().toString();
        String sharedBuild = UUID.randomUUID().toString();
        createOperationsProject(project);
        seedOperationsBuild(runningBuild, project, "RUNNING");
        seedOperationsBuild(sharedBuild, project, "QUEUED");
        jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until = ? WHERE id = ?",
            System.currentTimeMillis() + 120000,
            runningBuild);
        seedOperationsRun(running,
            project,
            "[]",
            "{}",
            "WAITING",
            runningBuild);
        seedOperationsRun(shared, project, "[]", "{}", "WAITING", sharedBuild);
        seedOperationsRun(survivor, project, "[]", "{}", "WAITING", null);
        jdbcTemplate.update("INSERT INTO upstream_workflow_runtime (run_id,nodes_json) VALUES (?,?)",
            survivor,
            "{\"build\":{\"state\":\"WAITING\",\"buildId\":\"" +
                sharedBuild +
                "\"}}");
        workflowService.cancel(project, running, "admin");
        workflowService.executeNext();
        assertEquals("CANCELLING",
            workflowService.readRun(project, running).state());
        assertEquals("CANCELLING",
            jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id=?",
                String.class,
                runningBuild));
        workflowService.cancel(project, shared, "admin");
        workflowService.executeNext();
        assertEquals("CANCELLED",
            workflowService.readRun(project, shared).state());
        assertEquals("QUEUED",
            jdbcTemplate.queryForObject("SELECT state FROM spk_build_tasks WHERE id=?",
                String.class,
                sharedBuild));
        jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until = 0 WHERE id = ?",
            runningBuild);
        jdbcTemplate.update("UPDATE upstream_workflow_cancellations SET retry_at = 0 WHERE run_id = ?",
            running);
        workflowService.executeNext();
        assertEquals("CANCELLED",
            workflowService.readRun(project, running).state());
    }

    @Test
    @Transactional
    void searchesArchivedBuildOutputAndWorkflowLogsWithDatabasePagination() throws Exception {
        MockHttpSession administrator = login();
        String project = UUID.randomUUID().toString();
        String run = UUID.randomUUID().toString();
        String task = UUID.randomUUID().toString();
        String attempt = UUID.randomUUID().toString();
        createOperationsProject(project);
        seedOperationsRun(run, project, "[]", "{}", "FAILED", null);
        seedOperationsBuild(task, project, "FAILED");
        jdbcTemplate.update("INSERT INTO upstream_workflow_runtime (run_id,nodes_json) VALUES (?,?)",
            run,
            """
            {"node":{"state":"FAILED","log":["2026-12-08T17:00:00Z regressive-marker 节点失败"]}}
            """);
        String archive = Base64.getEncoder().encodeToString(gzipLog("first\ncomplete Regressive-Marker output\nlast\n"));
        String output =
            "SPK build archive " +
            attempt +
            "\n" +
            objectMapper
                .createObjectNode()
                .put("preview", "truncated prior preview")
                .put("archive", archive);
        jdbcTemplate.update("INSERT INTO spk_build_attempt_logs (task_id,attempt_id,output) VALUES (?,?,?)",
            task,
            attempt,
            output);
        assertEquals(1,
            jdbcTemplate.queryForObject("""
                SELECT count(*) FROM spk_build_attempt_logs l JOIN spk_build_tasks b ON b.id=l.task_id
                WHERE b.project_id=? AND l.attempt_id=?
                """,
                Integer.class,
                project,
                attempt));
        String path = "/api/admin/workflow-logs";
        mvc.perform(get(path)
                .param("keyword", "regressive-marker")
                .with(user("ordinary").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(path)
                .session(administrator)
                .param("keyword", "regressive-marker")
                .param("projectId", project)
                .param("pageSize", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items[0].runId").value(run));
        mvc.perform(get(path)
                .session(administrator)
                .param("keyword", "regressive-marker")
                .param("projectId", project)
                .param("pageSize", "1")
                .param("page", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].buildId").value(task))
            .andExpect(jsonPath("$.data.items[0].archiveAvailable").value(true))
            .andExpect(jsonPath("$.data.items[0].snippet").value("complete Regressive-Marker output"));
        mvc.perform(get(path)
                .session(administrator)
                .param("keyword", "regressive-marker")
                .param("source", "BUILD")
                .param("from", "1796749201000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @Transactional
    void retainsUploadFailuresForFilteredHistory() throws Exception {
        MockHttpSession administrator = login();
        Cookie token = csrfCookie();
        for (String name : List.of("history-fixture-one.spk",
            "history-fixture-two.spk")) {
            mvc.perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            name,
                            "application/octet-stream",
                            new byte[] { 0 }))
                    .session(administrator)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0010001"));
        }
        String path = "/api/admin/packages/upload-failures";
        mvc.perform(get(path).with(user("ordinary").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(path)
                .session(administrator)
                .param("keyword", "history-fixture")
                .param("errorCode", "0010001")
                .param("pageSize", "1")
                .param("page", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.page").value(2))
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].errorCode").value("0010001"))
            .andExpect(jsonPath("$.data.items[0].occurredAt").isNumber());
    }

    private void createOperationsProject(String project) {
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES (?, '运维验收流水线', 'https://github.com/example/operations-fixture', 'RELEASE', '', '')
            """,
            project);
    }

    private void seedOperationsRun(String run,
        String project,
        String steps,
        String candidate,
        String state,
        String build) {
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runs
                (id, project_id, revision, steps_json, candidate_json, state, next_step, created_at, available_at, build_id)
            VALUES (?, ?, 'fixture', ?, ?, ?, 0, 1, 1, ?)
            """,
            run,
            project,
            steps,
            candidate,
            state,
            build);
    }

    private void seedOperationsBuild(String build,
        String project,
        String state) {
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks
                (id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES (?, ?, 'https://github.com/example/operations-fixture', 'RELEASE', 'v1', 'fixture', 'fixture', ?,
                '2026-12-08T16:00:00Z')
            """,
            build,
            project,
            state);
    }

    @Test
    @Transactional
    void monitorGroupsAcrossPagesExcludeChildrenAndCountEachBuildOnce() throws Exception {
        String project = UUID.randomUUID().toString();
        createOperationsProject(project);
        seedOperationsBuild("sample-build", project, "FAILED");
        buildTasks.saveLogMetrics("sample-build",
            new BuildLogMetrics(0, 5, null));
        buildTasks.saveLogMetrics("sample-build",
            new BuildLogMetrics(2, 3, "依赖冲突"));
        String steps = """
        [{"id":"build","kind":"BUILD_SPK"},{"id":"review","kind":"APPROVAL"}]
        """;
        seedOperationsRun("monitor-fail",
            project,
            steps,
            "{\"ref\":\"v1\"}",
            "FAILED",
            "sample-build");
        seedOperationsRun("monitor-denied",
            project,
            steps,
            "{\"ref\":\"v1\"}",
            "SUCCEEDED",
            null);
        seedOperationsRun("monitor-child",
            project,
            steps,
            "{\"parentRunId\":\"monitor-fail\"}",
            "FAILED",
            null);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runtime (run_id,nodes_json) VALUES
            ('monitor-fail','{"build":{"state":"FAILED","buildId":"sample-build"},"other":{"buildId":"sample-build"}}'),
            ('monitor-denied','{"review":{"state":"SUCCEEDED","decision":false}}')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_run_timing (run_id,started_at,active_ms,approval_ms)
            VALUES ('monitor-fail',1,3000,400)
            """);
        jdbcTemplate.update("UPDATE upstream_workflow_runs SET created_at=57600000 WHERE id='monitor-denied'");
        MockHttpSession administrator = login();
        mvc.perform(get("/api/admin/workflow-runs")
                .session(administrator)
                .param("state", "ALL")
                .param("projectId", project)
                .param("pageSize", "1")
                .param("page", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.items.length()").value(1))
            .andExpect(jsonPath("$.data.items[0].run.id").value("monitor-fail"))
            .andExpect(jsonPath("$.data.metrics[0].reason").value("依赖冲突"))
            .andExpect(jsonPath("$.data.metrics[0].executionMs").value(2600))
            .andExpect(jsonPath("$.data.metrics[1].day").value("1970-01-02"))
            .andExpect(jsonPath("$.data.metrics[1].result").value("REJECTED"))
            .andExpect(jsonPath("$.data.cache.hits").value(2))
            .andExpect(jsonPath("$.data.cache.total").value(3))
            .andExpect(jsonPath("$.data.cache.builds").value(1));
        mvc.perform(get("/api/admin/workflow-runs")
                .session(administrator)
                .param("state", "ALL")
                .param("projectId", project)
                .param("from", "57600000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.cache.total").value(0));
    }

    @Test
    @Transactional
    void assignedWorkflowReviewRestrictsIdentityAndRecordsDecision() throws Exception {
        MockHttpSession administrator = login();
        Cookie token = csrfCookie();
        MvcResult created = mvc
            .perform(authenticatedPost("/api/admin/upstream/projects",
                    administrator,
                    token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"审批权限验证","repository":"https://github.com/example/approval-fixture",
                        "source":"RELEASE","refName":"","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String project = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String run = UUID.randomUUID().toString();
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_notification_connections (id,name,channel,address)
            VALUES ('approval-fixture','审批测试连接','WEBHOOK','https://example.test/callback')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runs
                (id, project_id, revision, steps_json, candidate_json, state, next_step, created_at, available_at)
            VALUES (?, ?, 'assigned-review', ?, '{"ref":"v1.2"}', 'QUEUED', 0, 1, -100)
            """,
            run,
            project,
            """
            [{"id":"check","kind":"APPROVAL","name":"人工确认","value":"WORKFLOW","after":[],
              "settings":{"approval":{"mode":"MANUAL","approver":"assigned-user","instructions":"核对验证日志",
              "notification":{"target":"approval-fixture","text":"{{project}} {{url}}"}}}}]
            """);
        workflowService.executeNext();
        assertEquals("WAITING", workflowService.readRun(project, run).state());
        assertEquals(1,
            jdbcTemplate.queryForObject("""
                SELECT count(*) FROM upstream_workflow_notification_deliveries
                WHERE run_id=? AND event_type='WAITING_APPROVAL' AND state='QUEUED'
                """,
                Integer.class,
                run));
        jdbcTemplate.update("UPDATE upstream_workflow_runs SET available_at=-100 WHERE id=?",
            run);
        workflowService.executeNext();
        assertEquals(1,
            jdbcTemplate.queryForObject("""
                SELECT count(*) FROM upstream_workflow_notification_deliveries WHERE run_id=?
                """,
                Integer.class,
                run));
        workflowNotifications.deliverNext();
        assertEquals(WorkflowNotificationResult.Code.HOST_NOT_ALLOWED,
            workflowNotifications.history(run).getFirst().diagnostic().code());
        WorkflowNotificationDeliveryDto first = workflowNotifications
            .history(run)
            .getFirst();
        assertEquals("FAILED", first.state());
        assertEquals(1, first.attempts());
        String resend =
            "/api/admin/upstream/projects/" +
            project +
            "/workflow/runs/" +
            run +
            "/notifications/" +
            first.id() +
            "/retry";
        mvc.perform(authenticatedPost(resend, administrator, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isOk());
        mvc.perform(authenticatedPost(resend, administrator, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isConflict());
        workflowNotifications.deliverNext();
        assertEquals(2,
            workflowNotifications.history(run).getFirst().attempts());
        assertEquals("FAILED",
            workflowNotifications.history(run).getFirst().state());
        String inbox = "/api/account/workflow-approvals";
        mvc.perform(get(inbox)).andExpect(status().isUnauthorized());
        mvc.perform(get(inbox)
                .with(user("other-user").roles("USER"))
                .param("keyword", "审批权限验证"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(inbox)
                .with(user("assigned-user").roles("USER"))
                .param("keyword", "审批权限验证")
                .param("pageSize", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].runId").value(run))
            .andExpect(jsonPath("$.data.items[0].waitingSince").isNumber());
        String monitor = "/api/admin/workflow-runs";
        mvc.perform(get(monitor).with(user("assigned-user").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(monitor)
                .session(administrator)
                .param("projectId", project)
                .param("state", "APPROVAL")
                .param("from", "0")
                .param("to", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].run.id").value(run))
            .andExpect(jsonPath("$.data.items[0].approvals[0].nodeName").value("人工确认"))
            .andExpect(jsonPath("$.data.metrics[0].day").value("1970-01-01"))
            .andExpect(jsonPath("$.data.metrics[0].amount").value(1))
            .andExpect(jsonPath("$.data.metrics[0].timed").value(0))
            .andExpect(jsonPath("$.data.cache.total").value(0));
        mvc.perform(get(monitor)
                .session(administrator)
                .param("projectId", project)
                .param("state", "ALL")
                .param("from", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        String path =
            "/api/account/workflow-approvals/" + project + "/" + run + "/check";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("other-user").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(path).session(administrator)).andExpect(status().isForbidden());
        mvc.perform(get(path).with(user("assigned-user").roles("USER")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("WAITING"))
            .andExpect(jsonPath("$.data.instructions").value("核对验证日志"))
            .andExpect(jsonPath("$.data.steps").doesNotExist());
        mvc.perform(post(path)
                .with(user("assigned-user").roles("USER"))
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approved":false,"note":"不通过"}
                    """)).andExpect(status().isOk());
        mvc.perform(get(path).with(user("assigned-user").roles("USER")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("REJECTED"))
            .andExpect(jsonPath("$.data.reviewer").value("assigned-user"))
            .andExpect(jsonPath("$.data.note").value("不通过"));
        assertNotNull(workflowService.readRun(project, run).timing().startedAt());
        assertNotNull(workflowService.readRun(project, run).timing().approvalMs());
        mvc.perform(get(inbox)
                .with(user("assigned-user").roles("USER"))
                .param("keyword", "审批权限验证"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(post(path)
                .with(user("assigned-user").roles("USER"))
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approved":true}
                    """)).andExpect(status().isConflict());
    }

    @Test
    void deletesOnlyFinishedRunsAndCleansTheirStagedFilesAndBuildRecords() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String projectsRoute = "/api/admin/upstream/projects";
        MvcResult project = mvc
            .perform(authenticatedPost(projectsRoute, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"删除验收项目","repository":"https://github.com/example/delete-fixture",
                        "source":"RELEASE","refName":"","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(project.getResponse().getContentAsString(),
            "$.data.id");
        String parent = UUID.randomUUID().toString();
        String child = UUID.randomUUID().toString();
        String task = "delete-workflow-build";
        insertLeasedTask(task);
        jdbcTemplate.update("UPDATE spk_build_tasks SET state='FAILED', project_id=? WHERE id=?",
            projectId,
            task);
        jdbcTemplate.update("INSERT INTO spk_build_attempt_logs VALUES (?, 'attempt', 'output')",
            task);
        String insert = """
        INSERT INTO upstream_workflow_runs
            (id, project_id, revision, steps_json, candidate_json, state, next_step, build_id, created_at, available_at)
        VALUES (?, ?, 'test', '[]', ?, ?, 0, ?, 1, 1)
        """;
        jdbcTemplate.update(insert, parent, projectId, "{}", "FAILED", task);
        jdbcTemplate.update(insert,
            child,
            projectId,
            "{\"candidate\":{},\"parentRunId\":\"" + parent + "\"}",
            "RUNNING",
            null);
        Path staging = Files.createDirectories(directory.resolve("artifacts/workflow-staging"));
        Path rootFile = Files.writeString(staging.resolve(parent + "-download.spk"),
            "staged");
        Path childFile = Files.writeString(staging.resolve(child + "123.part"),
            "partial");
        Path shared = Files.writeString(staging.resolve("not-owned.spk"),
            "shared");
        String runRoute =
            projectsRoute + "/" + projectId + "/workflow/runs/" + parent;
        String taskRoute = "/api/admin/builds/" + task;
        try {
            mvc.perform(delete(runRoute)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            mvc.perform(delete(taskRoute)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            mvc.perform(delete(projectsRoute + "/" + projectId)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            assertTrue(Files.exists(rootFile));
            jdbcTemplate.update("UPDATE upstream_workflow_runs SET state='FAILED' WHERE id=?",
                child);
            mvc.perform(delete(runRoute)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            assertFalse(Files.exists(rootFile));
            assertFalse(Files.exists(childFile));
            assertTrue(Files.exists(shared));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM upstream_workflow_runs WHERE id IN (?, ?)",
                    Integer.class,
                    parent,
                    child));
            mvc.perform(delete(taskRoute)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_attempt_logs WHERE task_id=?",
                    Integer.class,
                    task));
            mvc.perform(delete(projectsRoute + "/" + projectId)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM upstream_projects WHERE id=?",
                    Integer.class,
                    projectId));
        } finally {
            Files.deleteIfExists(rootFile);
            Files.deleteIfExists(childFile);
            Files.deleteIfExists(shared);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id=?",
                projectId);
            jdbcTemplate.update("DELETE FROM spk_build_attempt_logs WHERE task_id=?",
                task);
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id=?", task);
        }
    }

    @Test
    @Transactional
    void purgesProjectHistoryAndRecipeScriptsWhileKeepingPublishedPackages() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"清理项目验收","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + project + "/pipelines";
        String revision = approveSplitRecipe(pipelines,
            """
            {"template":"application","packageStep":"app","stages":[
             {"stepKey":"app","name":"清理脚本","executor":"shell","image":"sha256:%s",
              "workDirectory":".","artifactPath":"dist","command":"mkdir -p dist","inputSteps":[]}
            ]}
            """.formatted("a".repeat(64)),
            session,
            token);
        String task = UUID.randomUUID().toString();
        String artifact = UUID.randomUUID().toString();
        insertLeasedTask(task);
        jdbcTemplate.update("""
            INSERT INTO spk_artifacts
                (id, package_id, version, arch, display_name, sha256, size_bytes, state, created_at)
            VALUES (?, 'retained-fixture', '1.0-1', 'noarch', 'Retained', ?, 1, 'PUBLISHED', ?)
            """,
            artifact,
            "a".repeat(64),
            Instant.now().toString());
        jdbcTemplate.update("UPDATE spk_build_tasks SET state='SUCCEEDED', project_id=?, pipeline_revision_id=?, artifact_id=? WHERE id=?",
            project,
            revision,
            artifact,
            task);
        jdbcTemplate.update("INSERT INTO spk_build_attempt_logs VALUES (?, 'attempt', 'output')",
            task);
        jdbcTemplate.update("INSERT INTO spk_build_scripts VALUES (?, ?, '.', 'printf old-script')",
            task,
            "sha256:" + "a".repeat(64));
        jdbcTemplate.update("INSERT INTO spk_build_recipe_versions VALUES ('purge-fixture', 1, ?, 'admin', 1)",
            revision);
        Path file = Files.writeString(directory.resolve("artifacts").resolve(artifact + ".spk"),
            "retained");
        try {
            mvc.perform(delete(projects + "/" + project)
                    .param("purgeHistory", "true")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isOk());
            for (String table : List.of("upstream_projects",
                "spk_build_tasks",
                "spk_build_pipeline_revisions")) {
                String id = switch (table) {
                    case "upstream_projects" -> project;
                    case "spk_build_tasks" -> task;
                    default -> revision;
                };
                assertEquals(0,
                    jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id=?",
                        Integer.class,
                        id),
                    table);
            }
            for (String table : List.of("spk_build_pipeline_stages",
                "spk_build_recipe_versions")) {
                assertEquals(0,
                    jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " +
                            table +
                            " WHERE revision_id=?",
                        Integer.class,
                        revision),
                    table);
            }
            for (String table : List.of("spk_build_scripts",
                "spk_build_attempt_logs")) {
                assertEquals(0,
                    jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE task_id=?",
                        Integer.class,
                        task),
                    table);
            }
            assertEquals("PUBLISHED",
                packageStore.find(artifact, true).getState());
            assertTrue(Files.exists(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void previewsOnlyExpiredDraftsWithoutPublicationOrOtherReferences() throws Exception {
        String path = "/api/admin/packages/retention-candidates";
        MockHttpSession session = login();
        String insert = """
        INSERT INTO spk_artifacts
            (id, package_id, version, arch, display_name, sha256, size_bytes, state, created_at)
        VALUES (?, ?, '1.0-1', 'noarch', ?, ?, 1, ?, ?)
        """;
        for (String id : List.of("expired-draft",
            "recent-draft",
            "released-artifact",
            "referenced-draft")) {
            String state = "released-artifact".equals(id)
                ? "PUBLISHED"
                : "DRAFT";
            String createdAt = "recent-draft".equals(id)
                ? Instant.now().toString()
                : "2000-01-01T00:00:00Z";
            jdbcTemplate.update(insert,
                id,
                id,
                id,
                "a".repeat(64),
                state,
                createdAt);
        }
        jdbcTemplate.update("""
            INSERT INTO spk_publication_events
                (id, artifact_id, previous_state, new_state, actor, occurred_at)
            VALUES ('retention-reference', 'referenced-draft', 'PUBLISHED', 'DRAFT', 'admin', '2000-01-01T00:00:00Z')
            """);
        Path archivedFile = directory.resolve("artifacts/expired-draft.spk");
        Path indexFile = archivedFile.resolveSibling("expired-draft.spk.dsm-v1.json");
        Files.writeString(archivedFile, "fixture");
        Files.writeString(indexFile, "{}");
        try {
            mvc.perform(get(path).param("minimumAgeDays", "90")).andExpect(status().isUnauthorized());
            mvc.perform(get(path).session(session).param("minimumAgeDays", "0")).andExpect(status().isBadRequest());
            mvc.perform(get(path).session(session).param("minimumAgeDays", "90"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value("expired-draft"));
            assertEquals("DRAFT",
                jdbcTemplate.queryForObject("SELECT state FROM spk_artifacts WHERE id = 'expired-draft'",
                    String.class));
            Cookie csrf = csrfCookie();
            String packagesPath = "/api/admin/packages/";
            mvc.perform(post(packagesPath + "referenced-draft/archive")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("minimumAgeDays", "90")).andExpect(status().isConflict());
            mvc.perform(post(packagesPath + "expired-draft/archive")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("minimumAgeDays", "90")).andExpect(status().isOk());
            mvc.perform(get(path).session(session).param("minimumAgeDays", "90")).andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(post(packagesPath + "expired-draft/publish")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            mvc.perform(post(packagesPath + "expired-draft/restore")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            mvc.perform(get(packagesPath + "expired-draft/publication-history").session(session)).andExpect(jsonPath("$.data.length()").value(2));
            mvc.perform(get(path).session(session).param("minimumAgeDays", "90")).andExpect(jsonPath("$.data[0].id").value("expired-draft"));
            String artifactPath = packagesPath + "expired-draft";
            mvc.perform(post(artifactPath + "/archive")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("minimumAgeDays", "90")).andExpect(status().isOk());
            mvc.perform(post(artifactPath + "/purge")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isConflict());
            assertTrue(Files.exists(archivedFile));
            jdbcTemplate.update("UPDATE spk_publication_events SET occurred_at = '2000-01-01T00:00:00Z' WHERE artifact_id = 'expired-draft'");
            mvc.perform(post(artifactPath + "/restore")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010009"));
            Files.delete(indexFile);
            Files.createDirectory(indexFile);
            Path blockedIndex = Files.writeString(indexFile.resolve("fixture"),
                "injected failure");
            try {
                mvc.perform(post(artifactPath + "/purge")
                        .session(session)
                        .cookie(csrf)
                        .header("X-XSRF-TOKEN", csrf.getValue()))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.errorCode").value("0010011"));
                assertFalse(Files.exists(archivedFile));
                assertEquals("PURGING",
                    jdbcTemplate.queryForObject("SELECT state FROM spk_artifacts WHERE id = 'expired-draft'",
                        String.class));
            } finally {
                Files.deleteIfExists(blockedIndex);
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(post(artifactPath + "/purge")
                        .session(session)
                        .cookie(csrf)
                        .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            }
            assertFalse(Files.exists(archivedFile));
            assertFalse(Files.exists(indexFile));
            assertEquals("PURGED",
                jdbcTemplate.queryForObject("SELECT state FROM spk_artifacts WHERE id = 'expired-draft'",
                    String.class));
            mvc.perform(get(artifactPath + "/publication-history").session(session)).andExpect(jsonPath("$.data.length()").value(5));
        } finally {
            Files.deleteIfExists(archivedFile);
            Files.deleteIfExists(indexFile);
            jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id IN ('referenced-draft','expired-draft')");
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id IN ('expired-draft','recent-draft','released-artifact','referenced-draft')");
        }
    }

    @Test
    void adminCanReadOperationalWarningsWithoutChangingSettings() throws Exception {
        String path = "/api/admin/platform/settings/warnings";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void scheduleUsesCommittedRevisionAndRejectsInvalidOverrides() throws Exception {
        String path = "/api/admin/platform/settings/automation";
        String statusPath = "/api/admin/upstream/projects/schedule-status";
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        ObjectNode original = (ObjectNode) objectMapper
            .readTree(mvc
                    .perform(get(path).session(session))
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
        ObjectNode edit = original.deepCopy();
        ObjectNode options = (ObjectNode) edit.path("services");
        options
            .put("zone", "Asia/Shanghai")
            .put("upstreamCron", "0 15 7 1 1 *")
            .put("maxDeliveries", 4);
        mvc.perform(put(path)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(edit.toString())).andExpect(status().isOk());
        try {
            mvc.perform(get(statusPath).session(session))
                .andExpect(jsonPath("$.data.cron").value("0 15 7 1 1 *"))
                .andExpect(jsonPath("$.data.zone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.nextCheckAt").isNumber());
            edit.put("revision", original.path("revision").asLong() + 1);
            options.put("upstreamCron", "invalid");
            mvc.perform(put(path)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(edit.toString())).andExpect(status().is4xxClientError());
            mvc.perform(get(path).session(session)).andExpect(jsonPath("$.data.services.maxDeliveries").value(4));
        } finally {
            original.put("revision", original.path("revision").asLong() + 1);
            mvc.perform(put(path)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original.toString())).andExpect(status().isOk());
        }
    }

    @Test
    void recoveredWarningDoesNotReopenUntilAnotherFailure() {
        PlatformWarningMonitor monitor = new PlatformWarningMonitor();
        PlatformSettingsService policy = Mockito.mock(PlatformSettingsService.class);
        ReflectionTestUtils.setField(monitor, "settings", policy);
        ReflectionTestUtils.setField(monitor, "events", warningEvents);
        ReflectionTestUtils.setField(monitor, "history", warningHistory);
        OperationalWarning warning = new OperationalWarning("QUEUE",
            "warning-test",
            1);
        String key = "QUEUE/warning-test";
        Mockito.when(policy.warnings()).thenReturn(List.of(warning, warning),
            List.of(warning),
            List.of(),
            List.of(),
            List.of(warning));
        try {
            for (int round = 0; round < 5; round++) monitor.check();
            assertEquals(List.of("ALERT_OPEN", "ALERT_RESOLVED", "ALERT_OPEN"),
                jdbcTemplate.queryForList("SELECT outcome FROM spk_platform_events WHERE category='OPERATIONS' AND subject_id=? ORDER BY rowid",
                    String.class,
                    key));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_platform_events WHERE category='OPERATIONS' AND subject_id=?",
                key);
        }
    }

    @Resource
    private PlatformEventMapper warningHistory;

    @Resource
    private PlatformEventService warningEvents;

    @Test
    void storesMirrorTokensSeparatelyAndRejectsStaleOrReferencedRemovals() throws Exception {
        String base = "/api/admin/platform/settings/";
        String origin = "https://mirror.example";
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        ObjectNode draft = objectMapper
            .createObjectNode()
            .put("origin", origin)
            .put("token", "temporary-test-token");
        mvc.perform(put(base + "mirrors")
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().is4xxClientError());
        mvc.perform(put(base + "mirrors")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isOk());
        JsonNode entry = objectMapper
            .readTree(mvc
                    .perform(get(base + "limits").session(session))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data")
            .path("managed")
            .get(0);
        org.junit.jupiter.api.Assertions.assertTrue(entry.path("authenticated").asBoolean());
        org.junit.jupiter.api.Assertions.assertEquals(3, entry.size());
        mvc.perform(put(base + "mirrors")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isConflict());
        draft.remove("token");
        draft.put("version", entry.get("version").asText());
        for (boolean clear : List.of(false, true)) {
            draft.put("clearToken", clear);
            mvc.perform(put(base + "mirrors")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isOk());
            JsonNode updated = objectMapper
                .readTree(mvc
                        .perform(get(base + "limits").session(session))
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray())
                .path("data")
                .path("managed")
                .get(0);
            assertEquals(!clear, updated.path("authenticated").asBoolean());
            draft.put("version", updated.path("version").asText());
        }
        ObjectNode original = (ObjectNode) objectMapper
            .readTree(mvc
                    .perform(get(base + "automation").session(session))
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
        ObjectNode policy = original.deepCopy();
        ((ObjectNode) policy.get("runtime"))
            .putArray("routes")
            .addObject()
            .put("name", "registry")
            .put("enabled", true)
            .put("source", "https://registry.npmjs.org")
            .put("destination", origin);
        mvc.perform(put(base + "automation")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(policy.toString())).andExpect(status().isOk());
        try {
            mvc.perform(post(base + "mirrors/remove")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isConflict());
        } finally {
            original.put("revision", policy.get("revision").asLong() + 1);
            mvc.perform(put(base + "automation")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original.toString())).andExpect(status().isOk());
            mvc.perform(post(base + "mirrors/remove")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isOk());
        }
    }

    @Test
    void versionsAutomationPolicyAndRejectsStaleOrUnsafeUpdates() throws Exception {
        String path = "/api/admin/platform/settings/automation";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        ObjectNode original = (ObjectNode) objectMapper
            .readTree(mvc
                    .perform(get(path).session(session))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .get("data");
        long revision = original.path("revision").asLong();
        ObjectNode draft = original.deepCopy().put("queueMinutes", 12);
        ObjectNode runtime = (ObjectNode) draft.get("runtime");
        runtime.put("buildSeconds", 120);
        runtime
            .putArray("routes")
            .addObject()
            .put("name", "npm")
            .put("source", "https://registry.npmjs.org")
            .put("destination", "https://invalid.example")
            .put("enabled", true);
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isBadRequest());
        runtime.putArray("routes");
        runtime.put("batchSeconds", 30);
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isBadRequest());
        runtime.put("batchSeconds", 220).put("acceptanceFirmware", "7.3-86009");
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isOk());
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isConflict());
            mvc.perform(get("/api/admin/platform/settings/target").session(session)).andExpect(jsonPath("$.data.firmware").value("7.3-86009"));
            mvc.perform(get(path + "/revisions").session(session)).andExpect(jsonPath("$.data[0].operator").value("admin"));
            mvc.perform(get(path).session(session))
                .andExpect(jsonPath("$.data.queueMinutes").value(12))
                .andExpect(jsonPath("$.data.runtime.buildSeconds").value(120));
        } finally {
            original.put("revision", revision + 1);
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original.toString())).andExpect(status().isOk());
        }
        mvc.perform(get(path + "/" + (revision + 1)).session(session)).andExpect(jsonPath("$.data.runtime.batchSeconds").value(220));
    }

    private MockHttpServletRequestBuilder policyUpdate(String route,
        MockHttpSession session,
        Cookie csrf,
        String fields) {
        return put(route)
            .session(session)
            .cookie(csrf)
            .header("X-XSRF-TOKEN", csrf.getValue())
            .contentType(MediaType.APPLICATION_JSON)
            .content(fields);
    }

    @Resource
    private ResourceFetchService resourceFetchService;

    @Test
    @Transactional
    void resourceFetchUsesStableInlinePathsAndIsolatesOtherSteps() throws Exception {
        String route =
            "/api/admin/platform/settings/resource-fetch?projectId=loop-fixture&nodeId=";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('loop-fixture','loop','','WORKSPACE','','')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
            VALUES('loop-fixture',0,'demo','[
              {"id":"script","kind":"SCRIPT"},
              {"id":"loop","kind":"FOR_EACH","call":{"steps":[{"id":"script","kind":"SCRIPT"}]}},
              {"id":"external","kind":"CALL","call":{"projectId":"other","steps":[{"id":"script","kind":"SCRIPT"}]}}
            ]')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES('loop-root','loop-fixture','demo','[]','{}','WAITING',0,1,1),
                  ('loop-child','loop-fixture','demo','[]','{"parentRunId":"loop-root"}','WAITING',0,2,2),
                  ('remote-child','loop-fixture','demo','[]','{"parentRunId":"loop-root"}','WAITING',0,3,3)
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runtime(run_id,nodes_json)
            VALUES('loop-root','{"script":{"buildId":"top"},"loop":{"children":["earlier","loop-child"]},"external":{"children":["remote-child"]}}'),
                  ('loop-child','{"script":{"buildId":"iteration"}}'),
                  ('remote-child','{"script":{"buildId":"called"}}')
            """);
        mvc.perform(policyUpdate(route + "script", session, token, "{\"batchSize\":10}")).andExpect(status().isOk());
        mvc.perform(policyUpdate(route + "loop/script",
                session,
                token,
                "{\"batchSize\":20}")).andExpect(status().isOk());
        assertEquals(10,
            resourceFetchService.forTask("loop-fixture", "top").batchSize());
        assertEquals(20,
            resourceFetchService
                .forTask("loop-fixture", "iteration")
                .batchSize());
        assertEquals(180,
            resourceFetchService.forTask("loop-fixture", "called").batchSize());
        assertEquals(180,
            resourceFetchService.forTask("loop-fixture", "other").batchSize());
        mvc.perform(get(route + "external/script").session(session)).andExpect(status().isNotFound());
    }

    @Test
    @Transactional
    void resourceFetchLayersFollowTheClaimedNodeAndKeepAnAttemptSnapshot() throws Exception {
        String global = "/api/admin/platform/settings/resource-fetch";
        String legacy = "/api/admin/platform/settings/git-fetch";
        String project = global + "?projectId=local-fixture";
        String node = project + "&nodeId=compile";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('local-fixture','local','','WORKSPACE','','')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
            VALUES('local-fixture',0,'demo','[{"id":"compile","kind":"BUILD_APPLICATION"},{"id":"gate","kind":"APPROVAL"}]')
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES('policy-run','local-fixture','demo','[]','{}','WAITING',0,1,1)
            """);
        jdbcTemplate.update("""
            INSERT INTO upstream_workflow_runtime(run_id,nodes_json)
            VALUES('policy-run','{"compile":{"buildId":"policy-task"}}')
            """);
        insertQueuedLocalTask("policy-task");
        mvc.perform(get(global)).andExpect(status().isUnauthorized());
        mvc.perform(get(node).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.effective.cacheMaxMiB").value(4096))
            .andExpect(jsonPath("$.data.sources.cacheMaxMiB").value("default"));
        mvc.perform(policyUpdate(global,
                session,
                token,
                """
                {"timeoutSeconds":400,"cacheMaxMiB":1024,"batchSize":67,"concurrency":6}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.inherited.timeoutSeconds").value(600));
        mvc.perform(get(legacy).session(session))
            .andExpect(jsonPath("$.data.timeoutSeconds").value(400))
            .andExpect(jsonPath("$.data.cacheMaxMiB").doesNotExist());
        mvc.perform(policyUpdate(legacy,
                session,
                token,
                """
                {"timeoutSeconds":420,"lowSpeedSeconds":25,"maxAttempts":4,"archiveFallback":true,"archiveTimeoutSeconds":420}
                """)).andExpect(status().isOk());
        mvc.perform(policyUpdate(project,
                session,
                token,
                """
                {"concurrency":3,"batchSize":18,"lowSpeedSeconds":120}
                """)).andExpect(status().isOk());
        mvc.perform(policyUpdate(node,
                session,
                token,
                """
                {"batchSize":2,"maxAttempts":2,"cacheEnabled":false,"strategies":["git-batch-fetch","git-fetch"]}
                """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sources.batchSize").value("node"))
            .andExpect(jsonPath("$.data.inheritedSources.batchSize").value("project"))
            .andExpect(jsonPath("$.data.inherited.batchSize").value(18));
        mvc.perform(get(node).session(session))
            .andExpect(jsonPath("$.data.overrides.concurrency").doesNotExist())
            .andExpect(jsonPath("$.data.effective.timeoutSeconds").value(420))
            .andExpect(jsonPath("$.data.sources.timeoutSeconds").value("global"))
            .andExpect(jsonPath("$.data.effective.batchSize").value(2))
            .andExpect(jsonPath("$.data.sources.concurrency").value("project"));
        mvc.perform(post("/api/worker/builds/claim")
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4)))
                .param("executionVersion", "1")
                .param("buildLimit", "900")
                .param("builderLimit", "4")
                .param("clientLimit", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value("policy-task"))
            .andExpect(jsonPath("$.data.gitFetchSettings.maxAttempts").value(2))
            .andExpect(jsonPath("$.data.gitFetchSettings.archiveFallback").value(false))
            .andExpect(jsonPath("$.data.resourceFetchSettings.maxAttempts").value(2))
            .andExpect(jsonPath("$.data.resourceFetchSettings.cacheEnabled").value(false))
            .andExpect(jsonPath("$.data.resourceFetchSettings.cacheMaxMiB").value(1024))
            .andExpect(jsonPath("$.data.resourceFetchSettings.concurrency").value(3))
            .andExpect(jsonPath("$.data.resourceFetchSettings.strategies[0]").value("git-batch-fetch"));
        mvc.perform(policyUpdate(node, session, token, "{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.effective.batchSize").value(18))
            .andExpect(jsonPath("$.data.sources.batchSize").value("project"));
        assertEquals(2,
            jdbcTemplate.queryForObject("""
                SELECT json_extract(git_policy,'$.batchSize')
                FROM spk_attempt_policy JOIN spk_build_attempt_claims USING(attempt_id)
                WHERE task_id = 'policy-task'
                """,
                Integer.class));
        mvc.perform(get(project + "&nodeId=gate").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(global + "?nodeId=compile").session(session)).andExpect(status().isBadRequest());
        mvc.perform(policyUpdate(global,
                session,
                token,
                """
                {"timeoutSeconds":100}
                """)).andExpect(status().isConflict());
        mvc.perform(policyUpdate(legacy,
                session,
                token,
                """
                {"timeoutSeconds":100,"lowSpeedSeconds":25,"maxAttempts":4,"archiveFallback":true,"archiveTimeoutSeconds":420}
                """)).andExpect(status().isConflict());
        mvc.perform(get(legacy).session(session)).andExpect(jsonPath("$.data.timeoutSeconds").value(420));
    }

    @Test
    @Transactional
    void resourceFetchRejectsBadValuesAndRetainsExistingGitConfiguration() throws Exception {
        String route = "/api/admin/platform/settings/resource-fetch";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        jdbcTemplate.update("DELETE FROM platform_resource_fetch_settings");
        jdbcTemplate.update("UPDATE platform_git_fetch_settings SET timeout_seconds=350, max_attempts=1");
        new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql")).execute(jdbcTemplate.getDataSource());
        mvc.perform(get(route).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.effective.timeoutSeconds").value(350))
            .andExpect(jsonPath("$.data.effective.maxAttempts").value(1));
        for (String fields : List.of("{\"concurrency\":17}",
            "{\"batchSize\":1.5}",
            "{\"concurrency\":\"3\"}",
            "{\"archiveTimeoutSeconds\":900}",
            "{\"cacheMaxMiB\":127}",
            "{\"unknownKey\":true}",
            "{\"strategies\":[\"source-archive\",\"git-fetch\"]}",
            "{\"strategies\":[\"local-cache\"]}",
            "{\"strategies\":[\"git-fetch\",\"git-fetch\"]}",
            "{\"backoff\":\"unsupported\"}")) {
            mvc.perform(policyUpdate(route, session, token, fields)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void persistsGitFetchPolicyAndRejectsExcessTimeBudgets() throws Exception {
        String path = "/api/admin/platform/settings/git-fetch";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        byte[] response = mvc
            .perform(get(path).session(session))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        ObjectNode original = (ObjectNode) objectMapper
            .readTree(response)
            .get("data");
        ObjectNode draft = original
            .deepCopy()
            .put("timeoutSeconds", 300)
            .put("lowSpeedSeconds", 45);
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isOk());
            draft.put("lowSpeedSeconds", 301);
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString())).andExpect(status().isBadRequest());
            mvc.perform(get(path).session(session)).andExpect(jsonPath("$.data.lowSpeedSeconds").value(45));
        } finally {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original.toString())).andExpect(status().isOk());
        }
    }

    @Test
    void reportsEffectiveDeploymentSettingsOnlyToAdministrators() throws Exception {
        String path = "/api/admin/platform/settings";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.publicBaseUrl").value("https://spk.example"))
            .andExpect(jsonPath("$.data.storageDirectory").value(directory.resolve("artifacts").toString()))
            .andExpect(jsonPath("$.data.maxFileBytes").value(1073741824))
            .andExpect(jsonPath("$.data.maxRequestBytes").value(1073741824));
    }

    @Test
    @Transactional
    void githubSettingsRequireTheApiOriginAndNeverReturnTheToken() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/platform/settings/automation";
        GitCredentialDto credential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "release-api",
                "https://github.com",
                "fixture",
                true),
            "fixture-token");
        ObjectNode draft = objectMapper.valueToTree(workerPolicies.automation());
        ((ObjectNode) draft.path("services")).put("githubCredentialId",
            credential.id());
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isBadRequest());
        gitCredentialService.save(credential.id(),
            new GitCredentialDto(null,
                "release-api",
                "https://api.github.com",
                "fixture",
                true),
            "fixture-token");
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isOk());
        MvcResult saved = mvc
            .perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.services.githubCredentialId").value(credential.id()))
            .andReturn();
        assertFalse(saved.getResponse().getContentAsString().contains("fixture-token"));
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        upstream
            .expect(requestTo("https://api.github.com/repos/example/project/git/ref/tags/v1"))
            .andExpect(request ->
                assertEquals("Bearer fixture-token",
                    request.getHeaders().getFirst("Authorization")))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        "a".repeat(40) +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        Object client = ReflectionTestUtils.getField(github, "client");
        try {
            ReflectionTestUtils.setField(github, "client", builder.build());
            assertEquals("a".repeat(40),
                github
                    .preview("https://github.com/example/project",
                        "TAG",
                        "v1",
                        "")
                    .commitSha());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
    }

    @Test
    @Transactional
    void projectApiBindingWorksForPreviewAndChecksAndNeverBecomesAGitSecret() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        GitCredentialDto credential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "project-only",
                "https://api.github.com",
                "fixture",
                true),
            "fixture-project-token");
        String draft = """
        {"name":"project API","repository":"https://github.com/example/project",
          "source":"LATEST_TAG","refName":"synology-","fallbackBranch":"","githubCredentialId":"%s"}
        """.formatted(credential.id());
        String path = "/api/admin/upstream/projects";
        MvcResult saved = mvc
            .perform(authenticatedPost(path, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.githubCredentialId").value(credential.id()))
            .andReturn();
        String id = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        assertFalse(saved
                .getResponse()
                .getContentAsString()
                .contains("fixture-project-token"));
        assertEquals(credential.id(),
            upstreamProjectService.read(id).githubCredentialId());
        assertNull(upstreamProjectService.read(id).credentialId());
        mvc.perform(authenticatedPost(path, session, csrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("github.com", "git.example.org"))).andExpect(status().isBadRequest());
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer remote = MockRestServiceServer.bindTo(builder).build();
        String api = "https://api.github.com/repos/example/project";
        for (int n = 0; n < 2; n++) {
            remote
                .expect(requestTo(api + "/tags?per_page=100&page=1"))
                .andExpect(request ->
                    assertEquals("Bearer fixture-project-token",
                        request.getHeaders().getFirst("Authorization")))
                .andRespond(withSuccess("[{\"name\":\"synology-v3.13.0-r10098\"}]",
                        MediaType.APPLICATION_JSON));
            remote
                .expect(requestTo(api + "/git/ref/tags/synology-v3.13.0-r10098"))
                .andExpect(request ->
                    assertEquals("Bearer fixture-project-token",
                        request.getHeaders().getFirst("Authorization")))
                .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                            "a".repeat(40) +
                            "\"}}",
                        MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        try {
            ReflectionTestUtils.setField(github, "client", builder.build());
            mvc.perform(get("/api/admin/upstream/preview")
                    .session(session)
                    .param("repository", "https://github.com/example/project")
                    .param("source", "LATEST_TAG")
                    .param("ref", "synology-")
                    .param("githubCredentialId", credential.id())).andExpect(status().isOk());
            assertNull(upstreamProjectService.check(id).credentialId());
            assertEquals("synology-v3.13.0-r10098",
                upstreamProjectService.latestCheck(id).candidate().ref());
            remote.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
        gitCredentialService.save(credential.id(),
            new GitCredentialDto(null,
                "project-only",
                "https://api.github.com",
                "fixture",
                false),
            null);
        assertThrows(UpstreamException.class, () ->
            upstreamProjectService.check(id));
    }

    @Test
    @Transactional
    void githubProbeReturnsOnlyQuotaAndLoginMatchAndKeepsPolicy() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        GitCredentialDto credential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "test-api",
                "https://api.github.com",
                "fixture",
                true),
            "fixture-token");
        String path =
            "/api/admin/upstream/git-credentials/" + credential.id() + "/probe";
        String before = workerPolicies
            .automation()
            .services()
            .githubCredentialId();
        assertFalse(credential.githubApiBound());
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        upstream
            .expect(requestTo("https://api.github.com/user"))
            .andExpect(request ->
                assertEquals("Bearer fixture-token",
                    request.getHeaders().getFirst("Authorization")))
            .andRespond(withSuccess("{\"login\":\"Fixture\",\"email\":\"private@example.test\"}",
                    MediaType.APPLICATION_JSON)
                    .header("X-RateLimit-Limit", "5000")
                    .header("X-RateLimit-Remaining", "4921")
                    .header("X-RateLimit-Reset", "1800000000"));
        upstream
            .expect(requestTo("https://api.github.com/user"))
            .andRespond(withSuccess("{\"login\":\"another\"}",
                    MediaType.APPLICATION_JSON).header("X-RateLimit-Reset", "invalid"));
        upstream
            .expect(requestTo("https://api.github.com/user"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("secret-upstream-message"));
        Object client = ReflectionTestUtils.getField(github, "client");
        try {
            ReflectionTestUtils.setField(github, "client", builder.build());
            mvc.perform(post(path).session(session)).andExpect(status().isForbidden());
            MvcResult result = mvc
                .perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.usernameMatches").value(true))
                .andExpect(jsonPath("$.data.limit").value(5000))
                .andExpect(jsonPath("$.data.remaining").value(4921))
                .andExpect(jsonPath("$.data.resetAt").value(1800000000000L))
                .andReturn();
            String response = result.getResponse().getContentAsString();
            assertFalse(response.contains("fixture-token"));
            assertFalse(response.contains("private@example.test"));
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.usernameMatches").value(false))
                .andExpect(jsonPath("$.data.resetAt").doesNotExist());
            MvcResult rejected = mvc
                .perform(authenticatedPost(path, session, token))
                .andExpect(status().isBadGateway())
                .andReturn();
            assertFalse(rejected
                    .getResponse()
                    .getContentAsString()
                    .contains("secret-upstream-message"));
            assertEquals(before,
                workerPolicies.automation().services().githubCredentialId());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
    }

    @Test
    @Transactional
    void githubBindingCannotChangeOriginOrBeUsedForCheckout() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/upstream/git-credentials/";
        GitCredentialDto credential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "bound-api",
                "https://api.github.com",
                "fixture",
                true),
            "fixture-token");
        ObjectNode draft = objectMapper.valueToTree(workerPolicies.automation());
        ((ObjectNode) draft.path("services")).put("githubCredentialId",
            credential.id());
        mvc.perform(put("/api/admin/platform/settings/automation")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString())).andExpect(status().isOk());
        assertTrue(gitCredentialService
                .list()
                .stream()
                .anyMatch(c -> c.id().equals(credential.id()) && c.githubApiBound()));
        assertThrows(UpstreamException.class, () ->
            gitCredentialService.resolve(credential.id(),
                "https://API.GITHUB.COM:443/example/project"));
        GitCredentialDto source = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "checkout",
                "https://github.com",
                "fixture",
                true),
            "source-token");
        mvc.perform(authenticatedPost(path + source.id() + "/probe", session, token)).andExpect(status().isBadRequest());
        mvc.perform(put(path + credential.id())
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"bound-api\",\"origin\":\"https://github.com\",\"username\":\"fixture\",\"enabled\":true,\"secret\":\"new-token\"}")).andExpect(status().isConflict());
        GitCredentialDto rotated = gitCredentialService.save(credential.id(),
            credential,
            "new-token");
        assertTrue(rotated.githubApiBound());
        assertEquals("new-token",
            gitCredentialService.resolveGithubApi(credential.id()).secret());
        gitCredentialService.save(credential.id(),
            new GitCredentialDto(null,
                "bound-api",
                "https://api.github.com",
                "fixture",
                false),
            null);
        mvc.perform(authenticatedPost(path + credential.id() + "/probe", session, token)).andExpect(status().isConflict());
    }

    @Test
    void savesGitCredentialAndDisablesItWithoutReturningTheSecret() throws Exception {
        String path = "/api/admin/upstream/git-credentials";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String secret = "test-only-git-token";
        ObjectNode draft = objectMapper
            .createObjectNode()
            .put("name", "Private Git fixture")
            .put("origin", "https://Git.Example:443/")
            .put("username", "builder")
            .put("enabled", true)
            .put("secret", secret);

        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        byte[] created = mvc
            .perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.origin").value("https://git.example"))
            .andExpect(jsonPath("$.data.secret").doesNotExist())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();

        String id = objectMapper
            .readTree(created)
            .path("data")
            .path("id")
            .asText();
        String query =
            "SELECT encrypted_secret FROM upstream_git_credentials WHERE id = ?";
        String encrypted = jdbcTemplate.queryForObject(query, String.class, id);
        assertNotNull(encrypted);
        assertFalse(encrypted.contains(secret));
        String matchingRepository = "https://git.example:443/team/private.git";
        assertTrue(secret.equals(gitCredentialService.resolve(id, matchingRepository).secret()));
        ServiceException mismatch = assertThrows(ServiceException.class, () ->
            gitCredentialService.resolve(id,
                "https://git.example:8443/team/private.git"));
        assertEquals("0030018", mismatch.getErrorCode());

        String taskId = "private-git-fixture";
        String lease = UUID.randomUUID().toString();
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at, lease_id, lease_until)
            VALUES (?, ?, ?, 'BRANCH', 'main', ?, ?, 'RUNNING', ?, ?, ?)
            """,
            taskId,
            "private-git-project",
            "https://github.com/example/private.git",
            "a".repeat(40),
            "sha256:" + "b".repeat(64),
            Instant.now().toString(),
            lease,
            Instant.now().plusSeconds(120).toEpochMilli());
        try {
            ObjectNode github = draft
                .deepCopy()
                .put("name", "GitHub worker credential")
                .put("origin", "https://github.com");
            byte[] workerCredential = mvc
                .perform(post(path)
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(github.toString()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
            String workerCredentialId = objectMapper
                .readTree(workerCredential)
                .path("data")
                .path("id")
                .asText();
            jdbcTemplate.update("UPDATE spk_build_tasks SET https_git_required = 1, git_credential_id = ? WHERE id = ?",
                workerCredentialId,
                taskId);
            String accessPath = "/api/worker/builds/" + taskId + "/git-access";
            mvc.perform(post(accessPath).session(session).param("leaseId", lease)).andExpect(status().isUnauthorized());
            mvc.perform(post(accessPath)
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4)))
                    .param("leaseId", "invalid")).andExpect(status().isConflict());
            byte[] authorization = mvc
                .perform(post(accessPath)
                        .with(httpBasic("spk-worker",
                                "0123456789abcdef".repeat(4)))
                        .param("leaseId", lease))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
            assertTrue(secret.equals(objectMapper
                        .readTree(authorization)
                        .path("data")
                        .path("secret")
                        .asText()));
        } finally {
            jdbcTemplate.update("UPDATE spk_build_tasks SET https_git_required = 0, git_credential_id = NULL WHERE id = ?",
                taskId);
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE id = ?",
                taskId);
        }

        draft.remove("secret");
        draft.put("enabled", false);
        mvc.perform(put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.secret").doesNotExist());
        assertEquals(encrypted,
            jdbcTemplate.queryForObject(query, String.class, id));
    }

    @Test
    void savesThirdPartySourceForReuseWithoutFetchingIt() throws Exception {
        String path = "/api/admin/sources/configurations";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String draft = """
        {"name":"DS920+ fixture","url":"https://saved-catalog.example/repository","firmware":"7.4-90080"}
        """;
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("saved-catalog.example",
                        "denied-catalog.example")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0060004"));
        MvcResult saved = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft
                            .strip()
                            .replace("}",
                                ",\"token\":\"fixture-catalog-token\"}")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.token").doesNotExist())
            .andExpect(jsonPath("$.data.firmware").value("7.4-90080"))
            .andReturn();
        String id = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        String matrix = path + "/" + id + "/matrix";
        mvc.perform(get(matrix).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].firmware").value("7.4-90080"));
        String targets = """
        [{"unique":"synology_geminilake_920+","arch":"geminilake","firmware":"7.3-81180"},
         {"unique":"synology_geminilake_920+","arch":"geminilake","firmware":"7.2-72806"}]
        """;
        mvc.perform(put(matrix)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(targets))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(put(matrix)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(targets.replace("7.2-72806", "6.2-72806"))).andExpect(status().isBadRequest());
        mvc.perform(get(matrix).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].firmware").value("7.3-81180"))
            .andExpect(jsonPath("$.data[1].firmware").value("7.2-72806"));
        String query =
            "SELECT ciphertext FROM spk_external_source_tokens WHERE source_id = ?";
        String ciphertext = jdbcTemplate.queryForObject(query,
            String.class,
            id);
        assertNotNull(ciphertext);
        assertFalse(ciphertext.contains("fixture-catalog-token"));
        mvc.perform(put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("7.4-90080", "7.2-72806")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(id));
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].url").value("https://saved-catalog.example/repository"))
            .andExpect(jsonPath("$.data[0].firmware").value("7.2-72806"))
            .andExpect(jsonPath("$.data[0].token").doesNotExist());
        assertEquals(ciphertext,
            jdbcTemplate.queryForObject(query, String.class, id));
        mvc.perform(put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("/repository", "/different"))).andExpect(status().isOk());
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT count(*) FROM spk_external_source_tokens WHERE source_id = ?",
                Integer.class,
                id));
        mvc.perform(authenticatedPost(path + "/missing/fetch", session, token))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.errorCode").value("0060009"));
    }

    @Test
    void exposesOnlyWebhookDeliveryStatusToAdministrators() throws Exception {
        String path = "/api/admin/platform/webhook";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.deliveries.length()").value(0))
            .andExpect(jsonPath("$.data.destination").doesNotExist())
            .andExpect(jsonPath("$.data.token").doesNotExist());
    }

    @Test
    @Transactional
    void validatesSmtpHostWhenSavingNotificationConnection() throws Exception {
        String path = "/api/admin/workflow-notifications/connections";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String draft = """
        {"name":"邮件配置验收","channel":"EMAIL","address":"%s","agentId":465,
         "corporation":"sender@example.test","recipient":"recipient@example.test",
         "secret":"fixture-smtp-authorization-code"}
        """;
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.formatted("smtp.other.example")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0030064"))
            .andExpect(jsonPath("$.msg").value("SMTP 主机未列入部署允许列表，请联系管理员在 SPK_WEBHOOK_ALLOWED_HOSTS 中登记"));
        MvcResult saved = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.formatted("smtp.fixture.example")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.channel").value("EMAIL"))
            .andExpect(jsonPath("$.data.address").value("smtp.fixture.example"))
            .andExpect(jsonPath("$.data.credentialConfigured").value(true))
            .andExpect(jsonPath("$.data.secret").isEmpty())
            .andReturn();
        String id = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + id + "/test", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"recipient":"invalid@@example.test"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.code").value("INVALID_RECIPIENT"))
            .andExpect(jsonPath("$.data.secret").doesNotExist());
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"name":"Webhook 配置验收","channel":"WEBHOOK","address":"https://smtp.other.example"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0090003"));
    }

    @Test
    void validatesCompressedPayloadBeforeAnUploadBecomesADraft() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String info = """
        package="payload-validation"
        version="1.0-1"
        arch="geminilake"
        """;
        byte[] validGzip = packagePayload(false);
        List<byte[]> invalidPayloads = List.of(new byte[] { 0 },
            Arrays.copyOf(validGzip, validGzip.length - 4));
        for (byte[] invalid : invalidPayloads) {
            mvc.perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            "package.spk",
                            "application/octet-stream",
                            spkWithPayload(info, null, invalid)))
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0010001"));
        }
        mvc.perform(get("/api/admin/packages").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.package_id == 'payload-validation')]").isEmpty());
        mvc.perform(multipart("/api/admin/packages")
                .file(new MockMultipartFile("file",
                        "package.spk",
                        "application/octet-stream",
                        spkWithPayload(info, null, packagePayload(true))))
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.package_id").value("payload-validation"))
            .andExpect(jsonPath("$.data.state").value("DRAFT"));
    }

    @Test
    void ordersPublishedCatalogVersionsBySpkNumberInsteadOfImportTime() throws Exception {
        String packageId = "catalog-version-order";
        SpkArtifactDto newer = packageStore.upload(new MockMultipartFile("file", spk("14.2.8-10", packageId)));
        SpkArtifactDto older = packageStore.upload(new MockMultipartFile("file", spk("14.2.8-9", packageId)));
        try {
            jdbcTemplate.update("UPDATE spk_artifacts SET created_at = ? WHERE id = ?",
                "2026-01-01T00:00:00Z",
                newer.getId());
            jdbcTemplate.update("UPDATE spk_artifacts SET created_at = ? WHERE id = ?",
                "2026-01-02T00:00:00Z",
                older.getId());
            for (SpkArtifactDto artifact : List.of(newer, older)) {
                packageStore.state(artifact.getId(),
                    "APPROVED",
                    "catalog-test");
                packageStore.state(artifact.getId(),
                    "PUBLISHED",
                    "catalog-test");
            }
            String versions =
                "$.data[?(@.package_id == '" + packageId + "')].version";
            mvc.perform(get("/api/public/packages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(versions).value(contains("14.2.8-10", "14.2.8-9")));
            mvc.perform(get("/api/public/packages/ds920-plus").param("firmware",
                    "7.4-90080"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(versions).value(contains("14.2.8-10", "14.2.8-9")));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id IN (?, ?)",
                older.getId(),
                newer.getId());
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id IN (?, ?)",
                older.getId(),
                newer.getId());
        }
    }

    @Test
    void keepsRestrictedPackagesOutOfPublicPublishingAndDownloads() throws Exception {
        byte[] bytes = spk("3.11.0-10095", "library-demo-native");
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        MvcResult response = mvc
            .perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            "library-demo-private.spk",
                            "application/octet-stream",
                            bytes))
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.public_release_blocked").value(true))
            .andReturn();
        String id = JsonPath.read(response.getResponse().getContentAsString(),
            "$.data.id");
        String route = "/api/admin/packages/" + id;
        try {
            mvc.perform(authenticatedPost(route + "/approve", session, token)).andExpect(status().isOk());
            mvc.perform(authenticatedPost(route + "/publish", session, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010018"));
            jdbcTemplate.update("UPDATE spk_artifacts SET state = 'PUBLISHED' WHERE id = ?",
                id);
            mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data[?(@.package_id == 'library-demo-native')]").isEmpty());
            mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[?(@.package == 'library-demo-native')]").isEmpty());
            mvc.perform(get("/downloads/" + id + ".spk")).andExpect(status().isNotFound());
            mvc.perform(get("/downloads/" + id + "/icon.png")).andExpect(status().isNotFound());
            mvc.perform(get(route + "/runtime-checks/file").session(session))
                .andExpect(status().isOk())
                .andExpect(content().bytes(bytes));
            mvc.perform(get(route + "/runtime-checks/file")
                    .session(session)
                    .header("Range", "bytes=16-")
                    .header("If-Range", "\"earlier-version\""))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(bytes));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id = ?",
                id);
            jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id = ?", id);
        }
    }

    @Test
    @Transactional
    void servesOnlyTheSelectedDraftThroughAnExpiringAcceptanceAddress() throws Exception {
        String packageId = "dsm-acceptance-address-fixture";
        byte[] firstBytes = spk("1.0-1", packageId);
        byte[] upgradeBytes = spk("1.0-2", packageId);
        SpkArtifactDto first = packageStore.upload(new MockMultipartFile("file", firstBytes));
        SpkArtifactDto upgrade = packageStore.upload(new MockMultipartFile("file", upgradeBytes));
        String base =
            "/api/admin/repository/ds920-plus/" + packageId + "/acceptance";
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();

        mvc.perform(get(base)).andExpect(status().isUnauthorized());
        mvc.perform(put(base)
                .session(session)
                .param("artifactId", first.getId())
                .param("create", "true")).andExpect(status().isForbidden());
        MvcResult created = mvc
            .perform(put(base)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("artifactId", first.getId())
                    .param("create", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value("1.0-1"))
            .andReturn();
        String url = objectMapper
            .readTree(created.getResponse().getContentAsByteArray())
            .path("data")
            .path("url")
            .asText();
        String path = URI.create(url).getPath();
        mvc.perform(put("/api/admin/packages/" + upgrade.getId() + "/dsm-categories")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    ["utilities"]
                    """)).andExpect(status().isOk());
        String firstDownload = path + "downloads/" + first.getId() + ".spk";
        String upgradeDownload = path + "downloads/" + upgrade.getId() + ".spk";
        String tokenHash = jdbcTemplate.queryForObject("SELECT token_hash FROM spk_dsm_acceptance_sources WHERE package_id = ?",
            String.class,
            packageId);
        assertNotNull(tokenHash);
        assertFalse(url.contains(tokenHash));
        mvc.perform(get(base).session(session)).andExpect(jsonPath("$.data.url").doesNotExist());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[?(@.package == '" + packageId + "')]").isEmpty());
        mvc.perform(get("/downloads/" + first.getId() + ".spk")).andExpect(status().isNotFound());
        mvc.perform(post(path)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("unique", "synology_geminilake_920+")
                .param("arch", "geminilake")
                .param("major", "7")
                .param("minor", "4")
                .param("build", "90080"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.packages[0].category[0]").value("utilities"))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example" + firstDownload));
        mvc.perform(get(firstDownload))
            .andExpect(status().isOk())
            .andExpect(content().bytes(firstBytes));
        mvc.perform(get(firstDownload).header("Range", "bytes=0-127"))
            .andExpect(status().isPartialContent())
            .andExpect(content().bytes(Arrays.copyOf(firstBytes, 128)));
        mvc.perform(get(upgradeDownload)).andExpect(status().isNotFound());

        mvc.perform(put(base)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .param("artifactId", upgrade.getId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.url").doesNotExist())
            .andExpect(jsonPath("$.data.version").value("1.0-2"));
        mvc.perform(get(firstDownload)).andExpect(status().isNotFound());
        mvc.perform(get(upgradeDownload))
            .andExpect(status().isOk())
            .andExpect(content().bytes(upgradeBytes));
        assertEquals("DRAFT",
            packageStore.find(upgrade.getId(), false).getState());

        jdbcTemplate.update("UPDATE spk_dsm_acceptance_sources SET expires_at = 0 WHERE package_id = ?",
            packageId);
        mvc.perform(get(upgradeDownload)).andExpect(status().isNotFound());
        mvc.perform(put(base)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .param("artifactId", upgrade.getId())).andExpect(status().isConflict());
        MvcResult replaced = mvc
            .perform(put(base)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("artifactId", upgrade.getId())
                    .param("create", "true"))
            .andExpect(status().isOk())
            .andReturn();
        String replacementUrl = objectMapper
            .readTree(replaced.getResponse().getContentAsByteArray())
            .path("data")
            .path("url")
            .asText();
        assertNotEquals(url, replacementUrl);
        String replacement =
            URI.create(replacementUrl).getPath() +
            "downloads/" +
            upgrade.getId() +
            ".spk";
        mvc.perform(get(replacement)).andExpect(status().isOk());
        mvc.perform(delete(base)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
        mvc.perform(get(replacement)).andExpect(status().isNotFound());
    }

    @Test
    void verifiesDraftBytesPrivatelyAndRecordsAnOperatorAttestation() throws Exception {
        byte[] spk = spk("14.83-1");
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        MvcResult uploaded = mvc
            .perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            "private-spk.spk",
                            "application/octet-stream",
                            spk))
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode artifact = objectMapper
            .readTree(uploaded.getResponse().getContentAsByteArray())
            .path("data");
        String id = artifact.path("id").asText();
        String path = "/api/admin/packages/" + id + "/runtime-checks";
        mvc.perform(get(path + "/file")).andExpect(status().isUnauthorized());
        mvc.perform(get("/downloads/" + id + ".spk")).andExpect(status().isNotFound());
        MvcResult file = mvc
            .perform(get(path + "/file").session(session))
            .andExpect(status().isOk())
            .andExpect(content().bytes(spk))
            .andReturn();
        assertEquals("no-store", file.getResponse().getHeader("Cache-Control"));
        mvc.perform(get(path).session(session)).andExpect(jsonPath("$.data.length()").value(0));
        String body = """
        {"sha256":"%s","firmware":"7.4-90080","result":"FAILED","notes":"隔离验收测试记录"}
        """;
        mvc.perform(authenticatedPost(path, session, csrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted("0".repeat(64))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010017"));
        mvc.perform(authenticatedPost(path, session, csrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.formatted(artifact.path("sha256").asText())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.result").value("FAILED"))
            .andExpect(jsonPath("$.data.actor").value("admin"));
        mvc.perform(get(path).session(session))
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].sha256").value(artifact.path("sha256").asText()));
        mvc.perform(get("/downloads/" + id + ".spk")).andExpect(status().isNotFound());
    }

    @Test
    void publishesDownloadsAndWithdrawsAnUploadedPackage() throws Exception {
        MockHttpSession session = login();
        Cookie writeToken = csrfCookie();
        String packageId = "publication-rollback-fixture";
        byte[] spk = spk("1.0-1", packageId);

        MockHttpServletResponse uploaded = mvc
            .perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            "demo.spk",
                            "application/octet-stream",
                            spk))
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("DRAFT"))
            .andReturn()
            .getResponse();
        JsonNode result = objectMapper.readTree(uploaded.getContentAsByteArray());
        String id = result.path("data").path("id").asText();
        String listedArtifact = "$.data[?(@.id == '" + id + "')]";
        mvc.perform(get("/api/admin/packages").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath(listedArtifact + ".maintainer").value(contains("SPK Platform")))
            .andExpect(jsonPath(listedArtifact + ".description").value(contains("用于群晖验收")))
            .andExpect(jsonPath(listedArtifact + ".sources[0]").value(contains("MANUAL")))
            .andExpect(jsonPath(listedArtifact + ".created_at").isNotEmpty());
        Path index = directory
            .resolve("artifacts")
            .resolve(id + ".spk.dsm-v1.json");
        assertFalse(Files.exists(index));
        Files.writeString(index, "broken");
        FileTime indexTime = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
        Files.setLastModifiedTime(index, indexTime);
        String compatibility = "/api/admin/packages/" + id + "/compatibility";
        mvc.perform(get(compatibility)).andExpect(status().isUnauthorized());
        mvc.perform(get(compatibility).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.minimumDsm").value("7.0-40000"))
            .andExpect(jsonPath("$.data.maintainer").value("SPK Platform"))
            .andExpect(jsonPath("$.data.description").value("用于群晖验收"));
        assertEquals(indexTime, Files.getLastModifiedTime(index));
        mvc.perform(get("/api/admin/packages").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath(listedArtifact + ".description").value(contains("用于群晖验收")));
        assertEquals("broken", Files.readString(index));
        String category = "/api/admin/packages/" + id + "/category";
        mvc.perform(put(category)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .param("category", "  系统工具  ")).andExpect(status().isOk());
        mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data").isEmpty());
        String download = "/downloads/" + id + ".spk";
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download)).andExpect(status().isNotFound());
        mvc.perform(get("/downloads/" + id + "/icon.png")).andExpect(status().isNotFound());

        String adminArtifact = "/api/admin/packages/" + id;
        mvc.perform(post(adminArtifact + "/publish")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010013"));
        Path reviewFile = directory.resolve("artifacts").resolve(id + ".spk");
        byte[] modified = spk.clone();
        modified[modified.length - 1] ^= 1;
        try {
            Files.write(reviewFile, modified);
            mvc.perform(post(adminArtifact + "/approve")
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010014"));
            Files.delete(reviewFile);
            mvc.perform(post(adminArtifact + "/approve")
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010014"));
        } finally {
            Files.write(reviewFile, spk);
        }
        mvc.perform(post(adminArtifact + "/approve")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        try {
            Files.write(reviewFile, modified);
            mvc.perform(post(adminArtifact + "/publish")
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010014"));
            mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        } finally {
            Files.write(reviewFile, spk);
        }
        mvc.perform(post("/api/admin/packages/" + id + "/publish")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].link").value("https://spk.example" + download));
        String compatibleCatalog = "/api/public/packages/ds920-plus";
        mvc.perform(get(compatibleCatalog))
            .andExpect(jsonPath("$.data[0].id").value(id))
            .andExpect(jsonPath("$.data[0].category").value("系统工具"));
        mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data[0].category").value("系统工具"));
        mvc.perform(put(category)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .param("category", "")).andExpect(status().isOk());
        mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data[0].category").isEmpty());
        String dsmCategories = adminArtifact + "/dsm-categories";
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].category").doesNotExist());
        mvc.perform(get(dsmCategories)).andExpect(status().isUnauthorized());
        mvc.perform(put(dsmCategories)
                .session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("[]")).andExpect(status().isForbidden());
        mvc.perform(put(dsmCategories)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    ["productivity","multimedia","multimedia"]
                    """)).andExpect(status().isOk());
        mvc.perform(put(dsmCategories)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    ["utilities","unknown"]
                    """)).andExpect(status().isBadRequest());
        mvc.perform(get(dsmCategories).session(session))
            .andExpect(jsonPath("$.data.length()").value(8))
            .andExpect(jsonPath("$.data[?(@.id == 'multimedia' && @.selected == true)]").isNotEmpty());
        mvc.perform(dsmQuery())
            .andExpect(jsonPath("$.packages[0].category.length()").value(2))
            .andExpect(jsonPath("$.packages[0].category[0]").value("multimedia"))
            .andExpect(jsonPath("$.packages[0].category[1]").value("productivity"));
        mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data[0].category").isEmpty());
        String creditPath = adminArtifact + "/catalog-credit";
        mvc.perform(get(creditPath)).andExpect(status().isUnauthorized());
        mvc.perform(put(creditPath)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"developerUrl":"https://account:secret@example.net"}
                    """)).andExpect(status().isBadRequest());
        mvc.perform(put(creditPath)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"developer":"Original","developerUrl":"https://example.org/source","publisher":"Team"}
                    """)).andExpect(status().isOk());
        mvc.perform(get(creditPath).session(session)).andExpect(jsonPath("$.data.publisher").value("Team"));
        for (String catalog : List.of(compatibleCatalog,
            "/api/public/packages")) {
            mvc.perform(get(catalog))
                .andExpect(jsonPath("$.data[0].maintainer").value("Original"))
                .andExpect(jsonPath("$.data[0].maintainer_url").value("https://example.org/source"))
                .andExpect(jsonPath("$.data[0].distributor").value("Team"))
                .andExpect(jsonPath("$.data[0].distributor_url").value("https://spk.example/?package=" + packageId));
        }
        mvc.perform(dsmQuery())
            .andExpect(jsonPath("$.packages[0].maintainer").value("Original"))
            .andExpect(jsonPath("$.packages[0].distributor").value("Team"));
        assertArrayEquals(spk, Files.readAllBytes(reviewFile));
        mvc.perform(put(creditPath)
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isOk());
        mvc.perform(get("/api/public/packages")).andExpect(jsonPath("$.data[0].maintainer_url").value("https://example.org/original"));
        mvc.perform(get(compatibleCatalog).param("firmware", "7.2-72806")).andExpect(jsonPath("$.data[0].id").value(id));
        mvc.perform(get(compatibleCatalog).param("firmware", "7.0-39999")).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(compatibleCatalog).param("firmware", "invalid")).andExpect(status().isBadRequest());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].thumbnail[0]").value("https://spk.example/downloads/" + id + "/icon.png"));
        mvc.perform(dsmQuery().param("language", "CHS"))
            .andExpect(jsonPath("$.packages[0].dname").value("验收套件"))
            .andExpect(jsonPath("$.packages[0].desc").value("用于群晖验收"));
        mvc.perform(dsmQuery().param("language", "jpn"))
            .andExpect(jsonPath("$.packages[0].dname").value("Acceptance"))
            .andExpect(jsonPath("$.packages[0].desc").value("Install verification"));
        mvc.perform(post("/repository")
                .servletPath("/repository")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("unique", "synology_geminilake_920+")
                .formField("arch", "geminilake")
                .formField("major", "7")
                .formField("minor", "4")
                .formField("build", "90080"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages[0].version").value("1.0-1"));
        mvc.perform(dsmQuery())
            .andExpect(jsonPath("$.packages[0].maintainer").value("SPK Platform"))
            .andExpect(jsonPath("$.packages[0].maintainer_url").value("https://example.org/original"))
            .andExpect(jsonPath("$.packages[0].distributor").value("Packager"))
            .andExpect(jsonPath("$.packages[0].distributor_url").value("https://spk.example/?package=demo"))
            .andExpect(jsonPath("$.packages[0].changelog").value("Updated &lt;metadata&gt;"))
            .andExpect(jsonPath("$.packages[0].qinst").value(true))
            .andExpect(jsonPath("$.packages[0].start").value(false))
            .andExpect(jsonPath("$.packages[0].silent_upgrade").value(false));
        ObjectNode oldIndex = (ObjectNode) objectMapper.readTree(index.toFile());
        oldIndex.remove("iconAvailable");
        objectMapper.writeValue(index.toFile(), oldIndex);
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].thumbnail[0]").value("https://spk.example/downloads/" + id + "/icon.png"));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].package").value(packageId));
        mvc.perform(get(download))
            .andExpect(status().isOk())
            .andExpect(content().bytes(spk));
        mvc.perform(get("/downloads/" + id + "/icon.png"))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.IMAGE_PNG))
            .andExpect(content().bytes(ICON));
        mvc.perform(get(download).header("Range", "bytes=0-15")).andExpect(status().isPartialContent());
        mvc.perform(get(download).header("Range", "bytes=16-31")).andExpect(status().isPartialContent());
        mvc.perform(get(download).header("Range", "bytes=" + spk.length + "-")).andExpect(status().isRequestedRangeNotSatisfiable());
        mvc.perform(head(download)).andExpect(status().isOk());
        String statistics =
            "/api/admin/packages/" + id + "/download-statistics";
        mvc.perform(get(statistics)).andExpect(status().isUnauthorized());
        mvc.perform(get(statistics).session(session)).andExpect(jsonPath("$.data.count").value(2));

        String etag = mvc
            .perform(head(download))
            .andReturn()
            .getResponse()
            .getHeader("ETag");
        assertNotNull(etag);
        mvc.perform(get(download).header("Range", "bytes=16-").header("If-Range", etag))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Content-Range",
                    "bytes 16-" + (spk.length - 1) + "/" + spk.length))
            .andExpect(content().bytes(Arrays.copyOfRange(spk, 16, spk.length)));
        for (String stale : List.of("\"earlier-version\"", "W/" + etag)) {
            mvc.perform(get(download)
                    .header("Range", "bytes=16-")
                    .header("If-Range", stale))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", etag))
                .andExpect(header().doesNotExist("Content-Range"))
                .andExpect(content().bytes(spk));
        }

        MockHttpServletResponse updateUpload = mvc
            .perform(multipart("/api/admin/packages")
                    .file(new MockMultipartFile("file",
                            "demo-update.spk",
                            "application/octet-stream",
                            spk("1.0-98", packageId)))
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
        String updateId = objectMapper
            .readTree(updateUpload.getContentAsByteArray())
            .path("data")
            .path("id")
            .asText();
        String updatePath = "/api/admin/packages/" + updateId;
        mvc.perform(authenticatedPost(updatePath + "/approve", session, writeToken)).andExpect(status().isOk());
        mvc.perform(authenticatedPost(updatePath + "/publish", session, writeToken)).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value("1.0-98"));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].category[0]").value("multimedia"));
        mvc.perform(put(updatePath + "/dsm-categories")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("[]")).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].category").doesNotExist());
        mvc.perform(get(dsmCategories).session(session)).andExpect(jsonPath("$.data[?(@.selected == true)]").isEmpty());
        String offer =
            "/api/admin/repository/ds920-plus/" +
            packageId +
            "/offered-version";
        mvc.perform(get(offer)).andExpect(status().isUnauthorized());
        mvc.perform(get(offer).session(session))
            .andExpect(jsonPath("$.data.configured").value(true))
            .andExpect(jsonPath("$.data.version").value("1.0-98"));
        mvc.perform(authenticatedPost(adminArtifact + "/unlist", session, writeToken)).andExpect(status().isOk());
        String rollback =
            "/api/admin/repository/ds920-plus/" + packageId + "/rollback";
        mvc.perform(authenticatedPost(rollback, session, writeToken)
                .param("artifactId", id)
                .param("expectedVersion", "1.0-97"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010019"));
        mvc.perform(get(offer).session(session)).andExpect(jsonPath("$.data.automaticPublicationPaused").value(false));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value("1.0-98"));
        mvc.perform(authenticatedPost(rollback, session, writeToken)
                .param("artifactId", id)
                .param("expectedVersion", "1.0-98"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value("1.0-1"))
            .andExpect(jsonPath("$.data.automaticPublicationPaused").value(true));
        mvc.perform(get(offer).session(session))
            .andExpect(jsonPath("$.data.version").value("1.0-1"))
            .andExpect(jsonPath("$.data.automaticPublicationPaused").value(true));
        mvc.perform(dsmQuery())
            .andExpect(jsonPath("$.packages[0].version").value("1.0-1"))
            .andExpect(jsonPath("$.packages[0].link").value("https://spk.example" + download));
        mvc.perform(get("/downloads/" + updateId + ".spk")).andExpect(status().isNotFound());
        mvc.perform(get(download))
            .andExpect(status().isOk())
            .andExpect(content().bytes(spk));

        jdbcTemplate.update("UPDATE spk_artifacts SET state='APPROVED' WHERE id=?",
            updateId);
        String digest = jdbcTemplate.queryForObject("SELECT sha256 FROM spk_artifacts WHERE id=?",
            String.class,
            updateId);
        String runtimeChecksPath = updatePath + "/runtime-checks";
        String runtimeResult = """
        {"sha256":"%s","firmware":"7.4-90080","result":"%s","notes":"%s"}
        """;
        mvc.perform(authenticatedPost(runtimeChecksPath, session, writeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(runtimeResult.formatted(digest,
                        "PASSED",
                        "回退暂停流程测试"))).andExpect(status().isOk());
        assertFalse(packageStore.publishVerified(updateId,
                "7.4-90080",
                "upstream-build-sync",
                () -> true));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value("1.0-1"));
        String resume =
            "/api/admin/repository/ds920-plus/" +
            packageId +
            "/resume-auto-publication";
        mvc.perform(post(resume)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isUnauthorized());
        mvc.perform(post(resume).session(session)).andExpect(status().isForbidden());
        assertTrue(packageStore.automaticPublicationPaused(packageId));
        mvc.perform(authenticatedPost(resume, session, writeToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.automaticPublicationPaused").value(false));
        mvc.perform(authenticatedPost(runtimeChecksPath, session, writeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(runtimeResult.formatted(digest,
                        "INCOMPLETE",
                        "已启动，数据保留待确认")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.result").value("INCOMPLETE"));
        mvc.perform(get(runtimeChecksPath).session(session))
            .andExpect(jsonPath("$.data[0].result").value("INCOMPLETE"))
            .andExpect(jsonPath("$.data[1].result").value("PASSED"));
        mvc.perform(authenticatedPost(runtimeChecksPath, session, writeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(runtimeResult
                        .formatted(digest, "PASSED", "其他固件的验证记录")
                        .replace("7.4-90080", "7.4-90081"))).andExpect(status().isOk());
        jdbcTemplate.update("""
            INSERT INTO spk_runtime_checks (id, artifact_id, sha256, firmware, result, notes, actor, checked_at)
            VALUES (?, ?, ?, '7.4-90080', 'PASSED', '其他摘要的历史验证', 'test', ?)
            """,
            UUID.randomUUID().toString(),
            updateId,
            "0".repeat(64),
            Instant.now().toString());
        String resultPath = "$.data.runtimeResults['" + updateId + "']";
        mvc.perform(get("/api/admin/packages/page")
                .session(session)
                .param("queue", "publish")
                .param("pageSize", "100"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.runtimeFirmware").value("7.4-90080"))
            .andExpect(jsonPath(resultPath).value("INCOMPLETE"));
        assertFalse(packageStore.publishVerified(updateId,
                "7.4-90080",
                "upstream-build-sync",
                () -> true));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value("1.0-1"));
        mvc.perform(authenticatedPost(runtimeChecksPath, session, writeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(runtimeResult.formatted(digest,
                        "PASSED",
                        "本次完整实机复验通过"))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/packages/page")
                .session(session)
                .param("queue", "publish")
                .param("pageSize", "100"))
            .andExpect(status().isOk())
            .andExpect(jsonPath(resultPath).value("PASSED"));
        assertTrue(packageStore.publishVerified(updateId,
                "7.4-90080",
                "upstream-build-sync",
                () -> true));
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value("1.0-98"));
        mvc.perform(authenticatedPost(updatePath + "/unlist", session, writeToken)).andExpect(status().isOk());

        mvc.perform(post(adminArtifact + "/unlist")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download)).andExpect(status().isNotFound());
        try {
            Files.delete(reviewFile);
            mvc.perform(post(adminArtifact + "/publish")
                    .session(session)
                    .cookie(writeToken)
                    .header("X-XSRF-TOKEN", writeToken.getValue()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010014"));
            mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
            mvc.perform(get(download)).andExpect(status().isNotFound());
        } finally {
            Files.write(reviewFile, spk);
        }
        mvc.perform(post(adminArtifact + "/publish")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isOk());
        mvc.perform(post("/api/admin/packages/" + id + "/withdraw")
                .session(session)
                .cookie(writeToken)
                .header("X-XSRF-TOKEN", writeToken.getValue())).andExpect(status().isOk());
        mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download)).andExpect(status().isNotFound());
        mvc.perform(get("/downloads/" + id + "/icon.png")).andExpect(status().isNotFound());
        String history = "/api/admin/packages/" + id + "/publication-history";
        mvc.perform(get(history)).andExpect(status().isUnauthorized());
        mvc.perform(get(history).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(7))
            .andExpect(jsonPath("$.data[0].newState").value("WITHDRAWN"))
            .andExpect(jsonPath("$.data[1].actor").value("admin"));
        assertEquals("admin",
            jdbcTemplate.queryForObject("SELECT actor FROM spk_publication_events WHERE artifact_id = ? AND previous_state = 'APPROVED' AND new_state = 'PUBLISHED'",
                String.class,
                id));
        assertEquals(1,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_publication_events WHERE artifact_id = ? AND previous_state = 'PUBLISHED' AND new_state = 'WITHDRAWN'",
                Integer.class,
                id));
    }

    @Test
    @Transactional
    void replayIsPinnedUnpublishableAndRequiresEvidenceBeforeApproval() throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        String project = "repair-test";
        String base = "/api/admin/upstream/projects/" + project;
        String revisions =
            "/api/admin/builds/projects/" + project + "/pipelines";
        String image = "sha256:" + "f".repeat(64);
        String commit = "b".repeat(40);
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('repair-test','repair','https://github.com/fixture/repair','BRANCH','main','main')
            """);
        String info = """
        package="replay-fixture"
        version="2.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Replay"
        maintainer="SPK Platform"
        """;
        ObjectNode recipe = objectMapper
            .createObjectNode()
            .put("template", "python")
            .put("image", image)
            .put("workDirectory", ".")
            .put("artifactPath", "app")
            .put("serviceScript", "#!/bin/sh\nexit 0\n")
            .put("packageInfo", info);
        String pipeline = JsonPath.read(mvc
                .perform(authenticatedPost(revisions, admin, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(recipe.toString()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(revisions + "/" + pipeline + "/approve",
                admin,
                token)).andExpect(status().isOk());
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES('broken','repair-test','https://github.com/fixture/repair','BRANCH','main',?,?,'FAILED',?,?)
            """,
            commit,
            image,
            Instant.now().toString(),
            pipeline);
        jdbcTemplate.update("""
            INSERT INTO spk_ai_recipe_repairs(id,task_id,revision_id,started_at,status,changes)
            VALUES('fix','broken',?,0,'SUGGESTED','{"artifactPath":{"before":"app","after":"output"}}')
            """,
            pipeline);
        jdbcTemplate.update("""
            INSERT INTO spk_ai_recipe_repairs(id,task_id,revision_id,started_at,status,changes)
            VALUES('other','broken',?,-1,'SUGGESTED','{"workDirectory":{"before":".","after":"src"}}')
            """,
            pipeline);
        String replay = base + "/recipe-repairs/broken/fix/replay";
        mvc.perform(authenticatedPost(base + "/recipe-repair", admin, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper
                        .createObjectNode()
                        .put("taskId", "broken")
                        .put("commitSha", commit)
                        .put("excerpt",
                            "Authorization: Bearer synthetic_fixture")
                        .toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0050029"));
        mvc.perform(authenticatedPost(replay.replace("repair-test", "other"),
                admin,
                token)).andExpect(status().isConflict());
        mvc.perform(authenticatedPost(replay, admin, token).contentType(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].replayState").value("QUEUED"));
        mvc.perform(authenticatedPost(replay, admin, token)).andExpect(status().isConflict());
        BuildClaimDto claim = buildTaskService.claim(true,
            true,
            8,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(claim);
        assertEquals(commit, claim.task().commitSha());
        assertNull(buildTaskService.heartbeat(claim.task().id(),
                claim.leaseId(),
                "claimed",
                "synthetic private build tail"));
        assertNull(buildTaskService.progress(claim.task().id()).logTail());
        assertEquals("output", claim.pipeline().artifactPath());
        assertNull(claim.pipeline().approvedBy());
        String approve = revisions + "/" + claim.pipeline().id() + "/approve";
        mvc.perform(authenticatedPost(approve, admin, token)).andExpect(status().isConflict());
        assertThrows(BuildException.class, () ->
            buildTaskService.finish(claim.task().id(),
                claim.leaseId(),
                null,
                null,
                List.of("claimed:0", "upload-spk:2"),
                null,
                null,
                null,
                null,
                new MockMultipartFile("file",
                    "replay.spk",
                    "application/octet-stream",
                    spkWithInfo(claim.pipeline().packageInfo()))));
        BuildTaskDto done = buildTaskService.finish(claim.task().id(),
            claim.leaseId(),
            null,
            null,
            List.of("claimed:0",
                "fetch-source:1",
                "build-spk:2",
                "assemble-spk:3",
                "validate-spk:4",
                "upload-spk:5"),
            null,
            null,
            null,
            null,
            new MockMultipartFile("file",
                "replay.spk",
                "application/octet-stream",
                spkWithInfo(claim.pipeline().packageInfo())));
        assertEquals("SUCCEEDED", done.state());
        assertNull(done.artifactId());
        assertEquals("FAILED", buildTasks.findSnapshot("broken").getState());
        mvc.perform(get(base + "/recipe-repairs/broken").session(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].digest").isNotEmpty())
            .andExpect(jsonPath("$.data[0].approvedBy").doesNotExist());
        mvc.perform(authenticatedPost(approve, admin, token)).andExpect(status().isOk());
        mvc.perform(get(base + "/recipe-repairs/broken").session(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].approvedBy").value("admin"));

        MvcResult queued = mvc
            .perform(authenticatedPost(replay.replace("/fix/", "/other/"),
                    admin,
                    token))
            .andReturn();
        assertEquals(200,
            queued.getResponse().getStatus(),
            queued.getResponse().getContentAsString());
        BuildClaimDto other = buildTaskService.claim(true,
            true,
            8,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(other);
        BuildTaskDto failed = buildTaskService.finish(other.task().id(),
            other.leaseId(),
            null,
            "build-spk",
            List.of("claimed:0", "fetch-source:1", "build-spk:2"),
            null,
            null,
            new MockMultipartFile("buildLog",
                "log",
                "text/plain",
                "synthetic fixture output".getBytes(StandardCharsets.UTF_8)),
            null,
            null);
        assertEquals("FAILED", failed.state());
        assertTrue(buildTaskService.logs(other.task().id()).isEmpty());
        mvc.perform(authenticatedPost(revisions + "/" + other.pipeline().id() + "/approve",
                admin,
                token)).andExpect(status().isConflict());
        mvc.perform(get(base + "/recipe-repairs/broken").session(admin))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[1].failureStage").value("build-spk"))
            .andExpect(jsonPath("$.data[1].digest").doesNotExist());
    }

    @Test
    @Transactional
    void authenticatedReplayRechecksTheOriginalGrantAndNeverReturnsItInHistory() throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        String credential = setupGitReplay(false);
        String endpoint =
            "/api/admin/upstream/projects/private-repair/recipe-repairs/failed-private";
        String replay = endpoint + "/change/replay";
        mvc.perform(authenticatedPost(endpoint + "/command/replay", admin, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0050030"));
        jdbcTemplate.update("UPDATE upstream_git_credentials SET enabled=0 WHERE id=?",
            credential);
        sqlSession.clearCache();
        mvc.perform(authenticatedPost(replay, admin, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040085"));
        jdbcTemplate.update("UPDATE upstream_git_credentials SET enabled=1 WHERE id=?",
            credential);
        jdbcTemplate.update("UPDATE upstream_projects SET repository='https://github.com/fixture/changed' WHERE id='private-repair'");
        sqlSession.clearCache();
        mvc.perform(get(endpoint).session(admin)).andExpect(jsonPath("$.data[0].gitBinding").value("STALE"));
        mvc.perform(authenticatedPost(replay, admin, token)).andExpect(status().isConflict());
        jdbcTemplate.update("UPDATE upstream_projects SET repository='https://github.com/fixture/private' WHERE id='private-repair'");
        sqlSession.clearCache();
        String history = mvc
            .perform(authenticatedPost(replay, admin, token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].gitBinding").value("ACTIVE"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(history.contains(credential));
        assertFalse(history.contains("fixture-git-secret"));
        assertNull(buildTaskService.claim(true,
                true,
                16,
                true,
                false,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto claim = buildTaskService.claim(true,
            true,
            16,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(claim);
        String id = claim.task().id();
        assertEquals("b".repeat(40), claim.task().commitSha());
        assertEquals("output", claim.pipeline().artifactPath());
        assertFalse(objectMapper.writeValueAsString(claim).contains(credential));
        assertFalse(objectMapper
                .writeValueAsString(claim)
                .contains("fixture-git-secret"));
        assertThrows(BuildException.class, () ->
            buildTaskService.gitAccess(id, "invalid-lease"));
        assertEquals("fixture-git-secret",
            buildTaskService.gitAccess(id, claim.leaseId()).secret());
        jdbcTemplate.update("DELETE FROM upstream_project_credentials WHERE project_id='private-repair'");
        sqlSession.clearCache();
        assertThrows(BuildException.class, () ->
            buildTaskService.gitAccess(id, claim.leaseId()));
        // 已取过源码的任务仍可结束，但项目解绑后不能凭此次结果批准修订。
        MockMultipartFile file = new MockMultipartFile("file",
            "repair.spk",
            "application/octet-stream",
            spkWithInfo(claim.pipeline().packageInfo()));
        assertThrows(BuildException.class, () ->
            buildTaskService.finish(id,
                claim.leaseId(),
                null,
                null,
                List.of("claimed:0",
                    "build-spk:1",
                    "assemble-spk:2",
                    "validate-spk:3",
                    "upload-spk:4"),
                null,
                null,
                null,
                null,
                file));
        BuildTaskDto done = buildTaskService.finish(id,
            claim.leaseId(),
            null,
            null,
            List.of("claimed:0",
                "fetch-source:1",
                "build-spk:2",
                "assemble-spk:3",
                "validate-spk:4",
                "upload-spk:5"),
            null,
            null,
            null,
            null,
            file);
        assertEquals("SUCCEEDED", done.state());
        assertNull(done.artifactId());
        String approve =
            "/api/admin/builds/projects/private-repair/pipelines/" +
            claim.pipeline().id() +
            "/approve";
        mvc.perform(authenticatedPost(approve, admin, token)).andExpect(status().isConflict());
        jdbcTemplate.update("INSERT INTO upstream_project_credentials VALUES('private-repair',?)",
            credential);
        sqlSession.clearCache();
        mvc.perform(authenticatedPost(approve, admin, token)).andExpect(status().isOk());
    }

    @Test
    @Transactional
    void authenticatedReplayRejectsChangedCredentialsAndPreparedPublicSources() throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        String credential = setupGitReplay(false);
        String replay =
            "/api/admin/upstream/projects/private-repair/recipe-repairs/failed-private/change/replay";
        jdbcTemplate.update("INSERT INTO spk_build_task_archives VALUES('failed-private','sourceArchive',?)",
            "c".repeat(64));
        mvc.perform(authenticatedPost(replay, admin, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040085"));
        jdbcTemplate.update("DELETE FROM spk_build_task_archives WHERE task_id='failed-private'");
        String replacement = gitCredentialService
            .save(null,
                new GitCredentialDto(null,
                    "other-replay",
                    "https://github.com",
                    "fixture",
                    true),
                "other-fixture-secret")
            .id();
        jdbcTemplate.update("UPDATE upstream_project_credentials SET credential_id=? WHERE project_id='private-repair'",
            replacement);
        sqlSession.clearCache();
        mvc.perform(authenticatedPost(replay, admin, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040085"));
        jdbcTemplate.update("UPDATE upstream_project_credentials SET credential_id=? WHERE project_id='private-repair'",
            credential);
        jdbcTemplate.update("UPDATE upstream_git_credentials SET origin='https://api.github.com' WHERE id=?",
            credential);
        sqlSession.clearCache();
        mvc.perform(authenticatedPost(replay, admin, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040085"));
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_replays WHERE repair_id='change'",
                Integer.class));
    }

    @Test
    @Transactional
    void authenticatedPackageReplayDoesNotIssueCredentialsForArchiveOnlyInputs() throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        setupGitReplay(true);
        String path =
            "/api/admin/upstream/projects/private-repair/recipe-repairs/failed-private/change/replay";
        mvc.perform(authenticatedPost(path, admin, token)).andExpect(status().isOk());
        BuildClaimDto claim = buildTaskService.claim(true,
            true,
            16,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(claim);
        assertEquals("c".repeat(64), claim.applicationArchive());
        assertTrue(claim.pipeline().packageInfo().contains("Updated description"));
        assertNull(buildTaskService.gitAccess(claim.task().id(), claim.leaseId()));
    }

    @ParameterizedTest
    @CsvSource({
        "other,true,false",
        "fixture,true,true",
        "fixture,false,false",
    })
    @Transactional
    void replayRevokesOldGrantOnIdentityChangeUnderSameCredentialId(String username,
        boolean enabled,
        boolean rotate) throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        String credential = setupGitReplay(false);
        String endpoint =
            "/api/admin/upstream/projects/private-repair/recipe-repairs/failed-private";
        mvc.perform(get(endpoint + "/candidates").with(user("ordinary").roles("USER"))).andExpect(status().isForbidden());
        GitCredentialDto rename = new GitCredentialDto(credential,
            "new label",
            "https://github.com",
            "fixture",
            true);
        gitCredentialService.save(credential, rename, null);
        mvc.perform(authenticatedPost(endpoint + "/change/replay", admin, token)).andExpect(status().isOk());
        BuildClaimDto claim = buildTaskService.claim(true,
            true,
            16,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(claim);
        String id = claim.task().id();
        assertNotNull(buildTaskService.gitAccess(id, claim.leaseId()));
        gitCredentialService.save(credential,
            new GitCredentialDto(credential,
                "new label",
                "https://github.com",
                username,
                enabled),
            rotate ? "updated-fixture-secret" : null);
        gitCredentialService.save(credential, rename, null);
        assertThrows(BuildException.class, () ->
            buildTaskService.gitAccess(id, claim.leaseId()));
        mvc.perform(get(endpoint).session(admin)).andExpect(jsonPath("$.data[0].gitBinding").value("STALE"));
        jdbcTemplate.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE id=?",
            id);
        jdbcTemplate.update("UPDATE spk_build_replays SET result_sha256=? WHERE task_id=?",
            "d".repeat(64),
            id);
        sqlSession.clearCache();
        mvc.perform(authenticatedPost("/api/admin/builds/projects/private-repair/pipelines/" +
                    claim.pipeline().id() +
                    "/approve",
                admin,
                token)).andExpect(status().isConflict());
    }

    private String setupGitReplay(boolean packageOnly) {
        String credential = gitCredentialService
            .save(null,
                new GitCredentialDto(null,
                    "git-repair",
                    "https://github.com",
                    "fixture",
                    true),
                "fixture-git-secret")
            .id();
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('private-repair','private','https://github.com/fixture/private','BRANCH','main','main')
            """);
        jdbcTemplate.update("INSERT INTO upstream_project_credentials VALUES('private-repair',?)",
            credential);
        String info = """
        package="repair-fixture"
        version="1.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Original description"
        maintainer="Test"
        """;
        String image = "sha256:" + (packageOnly ? "0" : "d").repeat(64);
        jdbcTemplate.update("""
            INSERT INTO spk_build_pipeline_revisions
                (id,project_id,template,image,work_directory,artifact_path,package_info,service_script,approved_by)
            VALUES('approved-private','private-repair',?,?,'.',?,?,'#!/bin/sh','admin')
            """,
            packageOnly ? "package" : "python",
            image,
            packageOnly ? "." : "app",
            info);
        jdbcTemplate.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,
                pipeline_revision_id,https_git_required,git_credential_id)
            VALUES('failed-private','private-repair','https://github.com/fixture/private','BRANCH','main',
                ?,?,'FAILED',?,'approved-private',1,?)
            """,
            "b".repeat(40),
            image,
            Instant.now().toString(),
            credential);
        if (packageOnly) jdbcTemplate.update("INSERT INTO spk_build_task_archives VALUES('failed-private','@application-input',?)",
            "c".repeat(64));
        ObjectNode change = objectMapper.createObjectNode();
        change
            .putObject(packageOnly ? "packageInfo" : "artifactPath")
            .put("after",
                packageOnly ? info.replace("Original", "Updated") : "output");
        jdbcTemplate.update("""
            INSERT INTO spk_ai_recipe_repairs VALUES
              ('change','failed-private','approved-private',1,'SUGGESTED',?),
              ('command','failed-private','approved-private',0,'SUGGESTED','{"workDirectory":{"after":"other"}}')
            """,
            change.toString());
        return credential;
    }

    @Test
    @Transactional
    void packagingReplayKeepsIconModeAndCannotValidateBuildOnlyChanges() throws Exception {
        MockHttpSession admin = login();
        Cookie token = csrfCookie();
        String revisions = "/api/admin/builds/projects/icons/pipelines";
        jdbcTemplate.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES('icons','icons','https://github.com/fixture/icons','BRANCH','main','main')
            """);
        String info = """
        package="icons-fixture"
        version="1.3-1"
        arch="armv8"
        os_min_ver="7.0-40000"
        description="Demo"
        maintainer="Test"
        """;
        for (String source : List.of("ARCHIVE", "PAYLOAD")) {
            ObjectNode recipe = objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("serviceScript", "#!/bin/sh")
                .put("packageInfo", info);
            if ("PAYLOAD".equals(source)) recipe.put("payloadIconPath",
                "logo.png");
            else recipe.putObject("packageIcon").put("mode", "ARCHIVE");
            String revision = JsonPath.read(mvc
                    .perform(authenticatedPost(revisions, admin, token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(recipe.toString()))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(),
                "$.data.id");
            mvc.perform(authenticatedPost(revisions + "/" + revision + "/approve",
                    admin,
                    token)).andExpect(status().isOk());
            jdbcTemplate.update("""
                INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
                VALUES(?,'icons','https://github.com/fixture/icons','BRANCH','main',?,?,'FAILED',?,?)
                """,
                source,
                "f".repeat(40),
                "sha256:" + "0".repeat(64),
                Instant.now().toString(),
                revision);
            buildTasks.saveTarget(source, "linux/arm64");
            jdbcTemplate.update("INSERT INTO spk_build_task_archives VALUES(?,'@application-input',?)",
                source,
                "a".repeat(64));
            for (String change : List.of("artifactPath",
                "serviceScript",
                "sensitive")) {
                String value = switch (change) {
                    case "serviceScript" -> "#!/bin/sh\nexit 0";
                    case "artifactPath" -> "dist";
                    default -> "tool --token synthetic_private_output";
                };
                ObjectNode changes = objectMapper.createObjectNode();
                changes.putObject(change).put("after", value);
                jdbcTemplate.update("INSERT INTO spk_ai_recipe_repairs VALUES(?,?,?,?,'SUGGESTED',?)",
                    source + change,
                    source,
                    revision,
                    0,
                    changes.toString());
            }
            String endpoint =
                "/api/admin/upstream/projects/icons/recipe-repairs/" + source;
            mvc.perform(authenticatedPost(endpoint + "/" + source + "artifactPath/replay",
                    admin,
                    token)).andExpect(status().isConflict());
            MvcResult result = mvc
                .perform(authenticatedPost(endpoint + "/" + source + "serviceScript/replay",
                        admin,
                        token))
                .andExpect(status().isOk())
                .andReturn();
            assertFalse(result
                    .getResponse()
                    .getContentAsString()
                    .contains("synthetic_private_output"));
            String icon = jdbcTemplate.queryForObject("""
                SELECT p.package_icon FROM spk_build_replays r
                JOIN spk_build_pipeline_revisions p ON p.id=r.revision_id
                JOIN spk_build_targets t ON t.task_id=r.task_id
                WHERE t.platform='linux/arm64' AND r.repair_id=?
                """,
                String.class,
                source + "serviceScript");
            assertEquals("PAYLOAD".equals(source) ? "payload:logo.png" : null,
                icon);
        }
    }

    @Test
    @Transactional
    void switchingVersionSourceReusesCommitAndProtectsThePublishedVersion() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String repository =
            "https://github.com/sspks-fixture/source-transition";
        String api =
            "https://api.github.com/repos/sspks-fixture/source-transition";
        String packageId = "source-transition-fixture";
        String initialCommit = "a".repeat(40);
        String laterCommit = "b".repeat(40);
        String firmware = "7.4-90080";
        ObjectNode project = objectMapper
            .createObjectNode()
            .put("name", "Source transition")
            .put("repository", repository)
            .put("source", "RELEASE");
        MvcResult saved = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(project.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        String builds = "/api/admin/builds/projects/" + projectId;
        String candidatePath = projects + "/" + projectId + "/candidate";
        String info = """
        package="source-transition-fixture"
        version="2.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Source transition"
        maintainer="SPK Platform"
        """;
        ObjectNode recipe = objectMapper
            .createObjectNode()
            .put("template", "python")
            .put("image", "sha256:" + "c".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "app")
            .put("serviceScript", "#!/bin/sh\nexit 0\n")
            .put("packageInfo", info);
        MvcResult revision = mvc
            .perform(authenticatedPost(builds + "/pipelines", session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(recipe.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String pipelineId = JsonPath.read(revision.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(builds + "/pipelines/" + pipelineId + "/approve",
                session,
                token)).andExpect(status().isOk());
        ObjectNode automation = objectMapper
            .createObjectNode()
            .put("enabled", true)
            .put("pipelineRevisionId", pipelineId)
            .put("versionBase", "2.0")
            .put("nextRevision", 1)
            .put("publishFirmware", firmware)
            .put("redistributionConfirmed", true)
            .put("buildFirstCandidate", true);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer githubFixture = MockRestServiceServer.bindTo(builder).build();
        githubFixture
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        githubFixture
            .expect(requestTo(api + "/git/ref/tags/v2.0.0"))
            .andRespond(withSuccess(gitRef(initialCommit), MediaType.APPLICATION_JSON));
        githubFixture
            .expect(requestTo(api + "/git/ref/heads/main"))
            .andRespond(withSuccess(gitRef(initialCommit), MediaType.APPLICATION_JSON));
        githubFixture
            .expect(requestTo(api + "/git/ref/heads/main"))
            .andRespond(withSuccess(gitRef(laterCommit), MediaType.APPLICATION_JSON));
        githubFixture
            .expect(requestTo(api +
                        "/compare/" +
                        initialCommit +
                        "..." +
                        laterCommit +
                        "?per_page=1"))
            .andRespond(withSuccess("{\"status\":\"ahead\"}",
                    MediaType.APPLICATION_JSON));
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            mvc.perform(put(builds + "/automation")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(automation.toString())).andExpect(status().isOk());
            UpstreamCheckDto release = upstreamProjectService.check(projectId);
            assertEquals("RELEASE", release.candidate().source());
            buildAutomationService.queue(projectId, release);
            BuildClaimDto claim = buildTaskService.claim(true,
                true,
                8,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT);
            assertNotNull(claim);
            assertEquals(projectId, claim.task().projectId());
            BuildTaskDto first = buildTaskService.finish(claim.task().id(),
                claim.leaseId(),
                null,
                null,
                List.of("claimed:0",
                    "fetch-source:1",
                    "build-spk:2",
                    "assemble-spk:3",
                    "validate-spk:4",
                    "upload-spk:5"),
                null,
                null,
                null,
                null,
                new MockMultipartFile("file",
                    "switch.spk",
                    "application/octet-stream",
                    spkWithInfo(claim.pipeline().packageInfo())));
            assertEquals("SUCCEEDED", first.state());
            String original = first.artifactId();
            packageStore.state(original, "APPROVED", "fixture");
            packageStore.state(original, "PUBLISHED", "fixture");
            packageStore.state(original, "UNLISTED", "fixture");

            project.put("source", "BRANCH").put("refName", "main");
            mvc.perform(put(projects + "/" + projectId)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(project.toString())).andExpect(status().isOk());
            assertFalse(buildAutomationService.settings(projectId).enabled());
            mvc.perform(get(candidatePath).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

            automation.put("versionBase", "1.9").put("nextRevision", 90);
            mvc.perform(put(builds + "/automation")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(automation.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0040032"));
            assertFalse(buildAutomationService.settings(projectId).enabled());

            automation.put("versionBase", "2.0").put("nextRevision", 2);
            mvc.perform(put(builds + "/automation")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(automation.toString())).andExpect(status().isOk());
            UpstreamCheckDto branch = upstreamProjectService.check(projectId);
            assertEquals("BRANCH", branch.candidate().source());
            assertEquals(initialCommit, branch.candidate().commitSha());
            buildAutomationService.queue(projectId, release);
            buildAutomationService.queue(projectId, branch);
            assertEquals(2,
                buildAutomationService.settings(projectId).nextRevision());
            assertEquals(1,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_tasks WHERE project_id = ?",
                    Integer.class,
                    projectId));
            assertEquals("UNLISTED",
                packageStore.find(original, false).getState());

            SpkArtifactDto older = packageStore.upload(new MockMultipartFile("file", spk("1.9-90", packageId)));
            mvc.perform(authenticatedPost("/api/admin/packages/" + older.getId() + "/runtime-checks",
                    session,
                    token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper
                            .createObjectNode()
                            .put("sha256", older.getSha256())
                            .put("firmware", firmware)
                            .put("result", "PASSED")
                            .put("notes", "verified older build")
                            .toString())).andExpect(status().isOk());
            assertFalse(packageStore.publishVerified(older.getId(),
                    firmware,
                    "fixture-automation",
                    () -> true));
            assertEquals("DRAFT",
                packageStore.find(older.getId(), false).getState());

            UpstreamCheckDto advanced = upstreamProjectService.check(projectId);
            assertEquals(laterCommit, advanced.candidate().commitSha());
            buildAutomationService.queue(projectId, advanced);
            buildAutomationService.queue(projectId, advanced);
            assertEquals(3,
                buildAutomationService.settings(projectId).nextRevision());
            assertEquals("2.0-2",
                jdbcTemplate.queryForObject("""
                    SELECT package_version FROM spk_build_tasks WHERE project_id = ? AND commit_sha = ? AND state = 'QUEUED'
                    """,
                    String.class,
                    projectId,
                    laterCommit));
            githubFixture.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            buildAutomationService.save(projectId,
                new BuildAutomationDto(false, null, null, 1, null, null, null),
                false);
        }
    }

    private String gitRef(String sha) {
        return """
        {"object":{"type":"commit","sha":"%s"}}
        """.formatted(sha);
    }

    @Test
    void savesAndUpdatesProjectConfigurationForAuthenticatedAdministrator() throws Exception {
        String path = "/api/admin/upstream/projects";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path + "/schedule-status")).andExpect(status().isUnauthorized());
        MockHttpSession session = login();
        mvc.perform(get(path + "/schedule-status").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.cron").doesNotExist())
            .andExpect(jsonPath("$.data.zone").value("UTC"));
        Cookie token = csrfCookie();
        mvc.perform(post(path + "/missing/candidate")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.errorCode").value("0030006"));
        String original = """
        {"name":"LibraryDemo","repository":"https://github.com/SampleOwner/library-demo",
        "source":"FALLBACK","refName":"v1","fallbackBranch":"codex/library-demo-custom","releaseAssetSuffix":".spk"}
        """;
        MockHttpServletResponse created = mvc
            .perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(original))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.fallbackBranch").value("codex/library-demo-custom"))
            .andExpect(jsonPath("$.data.releaseAssetSuffix").value(".spk"))
            .andExpect(jsonPath("$.data.deploymentPolicy").value("NATIVE_PREFERRED"))
            .andReturn()
            .getResponse();
        String id = objectMapper
            .readTree(created.getContentAsByteArray())
            .path("data")
            .path("id")
            .asText();
        String schedule = path + "/" + id + "/schedule";
        mvc.perform(get(schedule).session(session)).andExpect(jsonPath("$.data.intervalMinutes").value(0));
        mvc.perform(put(schedule)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .param("intervalMinutes", "30"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.intervalMinutes").value(30));
        assertTrue(upstreamScheduleService.claim(id, 1000));
        mvc.perform(get(schedule).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.nextCheckAt").value(1801000));
        assertFalse(upstreamScheduleService.claim(id, 1800999));
        assertTrue(upstreamScheduleService.claim(id, 1801000));
        mvc.perform(put(schedule)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .param("intervalMinutes", "10081")).andExpect(status().isBadRequest());
        mvc.perform(put(schedule)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .param("intervalMinutes", "0")).andExpect(jsonPath("$.data.intervalMinutes").value(0));
        assertTrue(upstreamScheduleService.claim(id, 1801000));
        checkSavedCandidate(path + "/" + id + "/candidate", session);
        enqueueBuild(id, session, token);
        verifiesRepositoryExpectedVersion(id, session, token);
        saveAndApprovePipeline(id, session, token);
        ObjectNode updated = (ObjectNode) objectMapper.readTree(original);
        updated.put("source", "RELEASE");
        updated.put("deploymentPolicy", "NATIVE_ONLY");
        mvc.perform(put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(updated.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.refName").value(""))
            .andExpect(jsonPath("$.data.deploymentPolicy").value("NATIVE_ONLY"));
        mvc.perform(get(path + "/" + id + "/candidate").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(id))
            .andExpect(jsonPath("$.data[0].source").value("RELEASE"));
        importSavedAsset(path + "/" + id + "/import", session);
        updated.put("includePrereleases", true);
        updated.put("releaseTagPrefix", "server-");
        mvc.perform(put(path + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(updated.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.includePrereleases").value(true))
            .andExpect(jsonPath("$.data.releaseTagPrefix").value("server-"));
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].includePrereleases").value(true))
            .andExpect(jsonPath("$.data[0].releaseTagPrefix").value("server-"));
        mvc.perform(get(path + "/" + id + "/candidate").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
    }

    private String verifiesDefaultVersionConflicts(String task,
        MockHttpSession session,
        Cookie token) throws Exception {
        String builds = "/api/admin/builds";
        ObjectNode inferred = (ObjectNode) objectMapper.readTree(task);
        inferred.remove("packageVersion");
        ObjectNode explicit = inferred
            .deepCopy()
            .put("packageVersion", "1.0-81");
        MvcResult occupyingTask = mvc
            .perform(authenticatedPost(builds, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(explicit.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String occupyingId = JsonPath.read(occupyingTask.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(builds, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(inferred.toString()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));
        String occupyingPath = builds + "/" + occupyingId;
        mvc.perform(authenticatedPost(occupyingPath + "/cancel", session, token)).andExpect(jsonPath("$.data.state").value("CANCELLED"));

        MvcResult inferredTask = mvc
            .perform(authenticatedPost(builds, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(inferred.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(inferredTask.getResponse().getContentAsString(),
            "$.data.id");
        String inferredPath = builds + "/" + id;
        mvc.perform(authenticatedPost(occupyingPath + "/retry", session, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));
        mvc.perform(authenticatedPost(inferredPath + "/cancel", session, token)).andExpect(jsonPath("$.data.state").value("CANCELLED"));
        mvc.perform(authenticatedPost(occupyingPath + "/retry", session, token)).andExpect(jsonPath("$.data.state").value("QUEUED"));
        mvc.perform(authenticatedPost(inferredPath + "/retry", session, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));

        mvc.perform(authenticatedPost(occupyingPath + "/cancel", session, token)).andExpect(jsonPath("$.data.state").value("CANCELLED"));
        mvc.perform(authenticatedPost(inferredPath + "/retry", session, token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        mvc.perform(authenticatedPost(inferredPath + "/cancel", session, token)).andExpect(jsonPath("$.data.state").value("CANCELLED"));
        ObjectNode repository = explicit
            .deepCopy()
            .put("image", "sha256:" + "a".repeat(64));
        repository.remove("pipelineRevisionId");
        MvcResult queuedRepository = mvc
            .perform(authenticatedPost(builds, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(repository.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String repositoryId = JsonPath.read(queuedRepository.getResponse().getContentAsString(),
            "$.data.id");
        String repositoryPath = builds + "/" + repositoryId;
        mvc.perform(authenticatedPost(inferredPath + "/retry", session, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));
        repository.put("image", "sha256:" + "c".repeat(64));
        mvc.perform(authenticatedPost(builds, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(repository.toString()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));
        mvc.perform(authenticatedPost(repositoryPath + "/cancel", session, token)).andExpect(status().isOk());
        mvc.perform(authenticatedPost(inferredPath + "/retry", session, token)).andExpect(status().isOk());
        mvc.perform(authenticatedPost(repositoryPath + "/retry", session, token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040014"));
        mvc.perform(authenticatedPost(inferredPath + "/cancel", session, token)).andExpect(status().isOk());
        return inferredPath;
    }

    private void verifiesRepositoryExpectedVersion(String projectId,
        MockHttpSession session,
        Cookie token) throws Exception {
        String version = "30.81-21";
        String request = """
        {"projectId":"%s","commitSha":"0123456789abcdef0123456789abcdef01234567",
         "image":"sha256:%s","packageVersion":"%s"}
        """.formatted(projectId, "a".repeat(64), version);
        MvcResult queued = mvc
            .perform(authenticatedPost("/api/admin/builds", session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageVersion").value(version))
            .andReturn();
        String id = JsonPath.read(queued.getResponse().getContentAsString(),
            "$.data.id");
        String workerPassword = "0123456789abcdef".repeat(4);
        MvcResult claimed = mvc
            .perform(post("/api/worker/builds/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(id))
            .andExpect(jsonPath("$.data.task.packageVersion").value(version))
            .andExpect(jsonPath("$.data.packageVersion").isEmpty())
            .andExpect(jsonPath("$.data.pipeline").isEmpty())
            .andExpect(jsonPath("$.data.nativePackageRequired").value(true))
            .andReturn();
        String lease = JsonPath.read(claimed.getResponse().getContentAsString(),
            "$.data.leaseId");
        String finish = "/api/worker/builds/" + id + "/finish";
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "fixture.spk",
                        "application/octet-stream",
                        spk("30.81-22", "repository-version-fixture")))
                .param("leaseId", lease)
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010015"));
        String nativeInfo = """
        package="repository-version-fixture"
        version="%s"
        arch="geminilake"
        """.formatted(version);
        byte[] dependencyPackage = spkWithInfo(nativeInfo +
                """
                install_dep_packages=ContainerManager
                install_dep_packages="python312"
                """);
        byte[] resourcePackage = spkWithInfo(nativeInfo,
            "{\"docker-project\":{\"projects\":[]}}");
        byte[] dependencyFilePackage = spkWithConfiguration(nativeInfo,
            Map.of("./conf/PKG_DEPS",
                "\uFEFF[ ContainerManager ]\r\nos_min_ver=7.2-60000\r\n"),
            packagePayload(false));
        byte[] legacyDependencyFilePackage = spkWithConfiguration(nativeInfo,
            Map.of("./conf/PKG_DEPS",
                "[python312]\n\n[dOcKeR]\npkg_min_ver=20.10\n"),
            packagePayload(false));
        for (byte[] artifact : List.of(dependencyPackage,
            resourcePackage,
            dependencyFilePackage,
            legacyDependencyFilePackage)) {
            mvc.perform(multipart(finish)
                    .file(new MockMultipartFile("file",
                            "container.spk",
                            "application/octet-stream",
                            artifact))
                    .param("leaseId", lease)
                    .with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040020"));
        }
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "bad-resource.spk",
                        "application/octet-stream",
                        spkWithInfo(nativeInfo, "{} {}")))
                .param("leaseId", lease)
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0010001"));
        assertNull(jdbcTemplate.queryForObject("SELECT artifact_id FROM spk_build_tasks WHERE id = ?",
                String.class,
                id));
        byte[] nativePackage = spkWithConfiguration(nativeInfo,
            Map.of("./conf/PKG_DEPS",
                "; [Docker]\n[python312]\npkg_min_ver=3.12\n"),
            packagePayload(false));
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "fixture.spk",
                        "application/octet-stream",
                        nativePackage))
                .param("leaseId", lease)
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.artifactVersion").value(version));
    }

    private void verifiesDefaultVersionArtifact(String taskPath,
        MockHttpSession session,
        Cookie token) throws Exception {
        mvc.perform(authenticatedPost(taskPath + "/retry", session, token)).andExpect(jsonPath("$.data.state").value("QUEUED"));
        MvcResult claim = mvc
            .perform(post("/api/worker/builds/claim")
                    .param("platformPipeline", "true")
                    .param("upgradeHooks", "true")
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(jsonPath("$.data.packageVersion").isEmpty())
            .andReturn();
        String claimed = claim.getResponse().getContentAsString();
        String taskId = JsonPath.read(claimed, "$.data.task.id");
        assertTrue(taskPath.endsWith("/" + taskId));
        String leaseId = JsonPath.read(claimed, "$.data.leaseId");
        String approvedInfo = JsonPath.read(claimed,
            "$.data.pipeline.packageInfo");
        String finish = "/api/worker/builds/" + taskId + "/finish";
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "wrong.spk",
                        "application/octet-stream",
                        spk("1.0-82")))
                .param("leaseId", leaseId)
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010015"));
        MvcResult finished = mvc
            .perform(multipart(finish)
                    .file(new MockMultipartFile("file",
                            "correct.spk",
                            "application/octet-stream",
                            rehearsedSpk(approvedInfo, "1.0-81")))
                    .param("leaseId", leaseId)
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.artifactVersion").value("1.0-81"))
            .andReturn();
        String artifactId = JsonPath.read(finished.getResponse().getContentAsString(),
            "$.data.artifactId");
        mvc.perform(get("/api/admin/builds/artifacts/" + artifactId).session(session)).andExpect(jsonPath("$.data[0].artifactVersion").value("1.0-81"));
        mvc.perform(get("/api/admin/builds").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(taskId))
            .andExpect(jsonPath("$.data[0].artifactVersion").value("1.0-81"));
    }

    private MockHttpServletRequestBuilder authenticatedPost(String path,
        MockHttpSession session,
        Cookie token) {
        return post(path)
            .session(session)
            .cookie(token)
            .header("X-XSRF-TOKEN", token.getValue());
    }

    @Test
    void managedPipelinesValidateDeclarationsAndReserveDeviceChecksForVerification() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String project = """
        {"name":"DS920 compatibility","repository":"https://github.com/example/ds920",
         "source":"BRANCH","refName":"main"}
        """;
        String projectId = JsonPath.read(mvc
                .perform(authenticatedPost("/api/admin/upstream/projects",
                        session,
                        token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(project))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + projectId + "/pipelines";
        String info = """
        package="target-compatibility"
        version="1.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Compatibility fixture"
        """;
        ObjectNode input = objectMapper
            .createObjectNode()
            .put("template", "python")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("serviceScript", "#!/bin/sh");
        for (String incompatible : List.of(info + "os_max_ver=\"7.0-39999\"\n",
            info + "os_max_ver=\"unknown\"\n",
            info + "model=\"synology_apollolake_918+\"\n",
            info +
                "model=\"synology_geminilake_920+\"\nexclude_model=\"SYNOLOGY_GEMINILAKE_920+\"\n",
            info + "exclude_arch=\"armv8 X86_64\"\n")) {
            mvc.perform(authenticatedPost(pipelines, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(input.put("packageInfo", incompatible).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040042"));
        }
        mvc.perform(get(pipelines).session(session)).andExpect(jsonPath("$.data.length()").value(0));
        input.put("packageInfo",
            info.replace("geminilake", "r1000") +
                "model=\"synology_r1000_923+\"\nos_max_ver=\"7.4-90079\"\nadminport=\"8184\"\n");
        mvc.perform(authenticatedPost(pipelines, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(input.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageInfo").value(containsString("dsmuidir=\"sspks-ui\"")));
        input.put("packageInfo",
            info +
                "model=\"synology_geminilake_920+\"\nos_max_ver=\"7.4-90080\"\n");
        MvcResult saved = mvc
            .perform(authenticatedPost(pipelines, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(input.toString()))
            .andExpect(status().isOk())
            .andReturn();
        String revision = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        String approval = pipelines + "/" + revision + "/approve";
        mvc.perform(authenticatedPost(approval, session, token)).andExpect(status().isOk());
        String approvedInfo = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.packageInfo");
        jdbcTemplate.update("UPDATE spk_build_pipeline_revisions SET package_info = ? WHERE id = ?",
            approvedInfo.replace("7.4-90080", "7.0-39999"),
            revision);
        mvc.perform(authenticatedPost(approval, session, token))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040042"));
        String build = """
        {"projectId":"%s","commitSha":"0123456789abcdef0123456789abcdef01234567","pipelineRevisionId":"%s"}
        """.formatted(projectId, revision);
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(build))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040042"));
        String automation = """
        {"enabled":true,"pipelineRevisionId":"%s","versionBase":"1.0","nextRevision":1}
        """.formatted(revision);
        mvc.perform(put("/api/admin/builds/projects/" + projectId + "/automation")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(automation))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040042"));
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_tasks WHERE project_id = ?",
                Integer.class,
                projectId));
    }

    @Test
    void fixesProjectAttributionAndIconInEachApprovedRevision() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(24, 12, BufferedImage.TYPE_INT_ARGB),
            "png",
            png);
        String upload = Base64.getEncoder().encodeToString(png.toByteArray());

        String projectsPath = "/api/admin/upstream/projects";
        ObjectNode project = objectMapper
            .createObjectNode()
            .put("name", "Metadata fixture")
            .put("repository", "https://github.com/example/metadata")
            .put("source", "BRANCH")
            .put("refName", "main");
        project
            .putObject("packageMetadata")
            .put("developer", "Upstream Team")
            .put("developerUrl", "https://example.org/app")
            .put("publisher", "SPK publisher")
            .put("iconUpload", upload)
            .put("iconPath", "assets/alternate.png");
        String projectId = JsonPath.read(mvc
                .perform(authenticatedPost(projectsPath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(project.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageMetadata.developer").value("Upstream Team"))
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelinePath =
            "/api/admin/builds/projects/" + projectId + "/pipelines";
        String rawInfo = """
        package="metadata-demo"
        version="1.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description_chs="套件说明"
        adminprotocol="http"
        adminport="30056"
        adminurl="/login"
        """;
        ObjectNode recipe = objectMapper
            .createObjectNode()
            .put("template", "python")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("serviceScript", "#!/bin/sh")
            .put("packageInfo",
                rawInfo + "install_dep_packages=\"ContainerManager>=1432\"\n");
        try {
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(recipe.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040020"));
            recipe.put("packageInfo",
                rawInfo.replace("/login", "//example.org"));
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(recipe.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040043"));
            recipe.put("packageInfo",
                rawInfo + "install_dep_packages=\"ffmpeg8:\"\n");
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(recipe.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040044"));
            String sourceInfo =
                rawInfo +
                "install_dep_packages=\"ffmpeg8>=8.0-1:Python3.14\"\n";
            recipe.put("packageInfo", sourceInfo);
            MvcResult created = mvc
                .perform(authenticatedPost(pipelinePath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(recipe.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageInfoSource").value(sourceInfo))
                .andExpect(jsonPath("$.data.packageIconSource").value("UPLOAD"))
                .andReturn();
            String revision = JsonPath.read(created.getResponse().getContentAsString(),
                "$.data.id");
            String originalInfo = JsonPath.read(created.getResponse().getContentAsString(),
                "$.data.packageInfo");
            assertTrue(originalInfo.contains("maintainer=\"Upstream Team\""));
            assertTrue(originalInfo.contains("maintainer_url=\"https://example.org/app\""));
            assertTrue(originalInfo.contains("distributor=\"SPK publisher\""));
            assertTrue(originalInfo.contains("distributor_url=\"https://spk.example/?package=metadata-demo\""));
            assertTrue(originalInfo.contains("description=\"套件说明\""));
            assertTrue(originalInfo.contains("description_chs=\"套件说明\""));
            assertTrue(originalInfo.contains("adminport=\"30056\""));
            assertTrue(originalInfo.contains("adminurl=\"login\""));
            assertTrue(originalInfo.contains("install_dep_packages=\"ffmpeg8>=8.0-1:Python3.14\""));
            assertEquals("base64:" + upload,
                jdbcTemplate.queryForObject("SELECT package_icon FROM spk_build_pipeline_revisions WHERE id = ?",
                    String.class,
                    revision));

            ObjectNode packaging = objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("serviceScript", "#!/bin/sh")
                .put("packageInfo",
                    sourceInfo +
                        "maintainer=\"Node developer\"\nmaintainer_url=\"https://example.org/node\"\n" +
                        "distributor=\"Node publisher\"\n");
            packaging.putObject("packageIcon").put("mode", "ARCHIVE");
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(packaging
                            .deepCopy()
                            .put("serviceScript",
                                "#!/bin/sh\nnohup /bin/sh -c 'exec exec ./release/run' &\n")
                            .toString())).andExpect(status().isBadRequest());
            MvcResult withArchive = mvc
                .perform(authenticatedPost(pipelinePath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(packaging.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageIconSource").isEmpty())
                .andReturn();
            String packagingInfo = JsonPath.read(withArchive.getResponse().getContentAsString(),
                "$.data.packageInfo");
            assertTrue(packagingInfo.contains("maintainer=\"Node developer\""));
            assertTrue(packagingInfo.contains("maintainer_url=\"https://example.org/node\""));
            assertTrue(packagingInfo.contains("distributor=\"Node publisher\""));

            packaging
                .putObject("packageIcon")
                .put("mode", "UPLOAD")
                .put("upload", "not-a-png");
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(packaging.toString())).andExpect(status().isBadRequest());
            packaging
                .putObject("packageIcon")
                .put("mode", "UPLOAD")
                .put("upload", upload);
            MvcResult withUpload = mvc
                .perform(authenticatedPost(pipelinePath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(packaging.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageIconSource").value("UPLOAD"))
                .andReturn();
            String uploadedRevision = JsonPath.read(withUpload.getResponse().getContentAsString(),
                "$.data.id");
            mvc.perform(authenticatedPost(pipelinePath + "/" + uploadedRevision + "/approve",
                    session,
                    token)).andExpect(status().isOk());
            packaging
                .putObject("packageIcon")
                .put("mode", "KEEP")
                .put("revisionId", uploadedRevision);
            mvc.perform(authenticatedPost(pipelinePath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(packaging.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageIconSource").value("UPLOAD"));

            project.putObject("packageMetadata");
            mvc.perform(put(projectsPath + "/" + projectId)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(project.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageMetadata.iconUpload").value(""));
            mvc.perform(authenticatedPost(pipelinePath + "/" + revision + "/approve",
                    session,
                    token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageIconSource").value("UPLOAD"))
                .andExpect(jsonPath("$.data.packageInfo").value(originalInfo));
            MvcResult next = mvc
                .perform(authenticatedPost(pipelinePath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(recipe.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageIconSource").isEmpty())
                .andReturn();
            String fallbackInfo = JsonPath.read(next.getResponse().getContentAsString(),
                "$.data.packageInfo");
            assertTrue(fallbackInfo.contains("maintainer=\"Metadata fixture\""));
            assertTrue(fallbackInfo.contains("maintainer_url=\"https://github.com/example/metadata\""));
            assertTrue(fallbackInfo.contains("distributor=\"SPK 平台\""));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_pipeline_revisions WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                projectId);
        }
    }

    @Test
    void publishesImmutableBuildRecipeVersionsFromApprovedRevisions() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String catalog = "/api/admin/builds/recipes";
        String key = "python-runtime-fixture";
        String projectId = JsonPath.read(mvc
                .perform(authenticatedPost("/api/admin/upstream/projects",
                        session,
                        token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"共享配方来源","repository":"https://github.com/example/shared-recipe",
                             "source":"BRANCH","refName":"main"}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + projectId + "/pipelines";
        ObjectNode draft = objectMapper
            .createObjectNode()
            .put("packageInfo",
                """
                package="shared-recipe"
                version="1.0-1"
                arch="geminilake"
                os_min_ver="7.4-90080"
                description="Fixture"
                """)
            .put("serviceScript", "#!/bin/sh\nexit 0")
            .put("packageStep", "runtime");
        ObjectNode stage = draft
            .putArray("stages")
            .addObject()
            .put("stepKey", "runtime")
            .put("name", "构建部署目录")
            .put("executor", "shell")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("command", "mkdir -p dist");
        stage.putArray("inputSteps");
        try {
            mvc.perform(get(catalog)).andExpect(status().isUnauthorized());
            for (int version : List.of(1, 2)) {
                stage.put("command",
                    "mkdir -p dist && echo " + version + " > dist/revision");
                String revision = JsonPath.read(mvc
                        .perform(authenticatedPost(pipelines, session, token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(draft.toString()))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                    "$.data.id");
                ObjectNode request = objectMapper
                    .createObjectNode()
                    .put("recipeKey", key)
                    .put("projectId", projectId)
                    .put("revisionId", revision);
                mvc.perform(authenticatedPost(catalog, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request.toString())).andExpect(status().isConflict());
                mvc.perform(authenticatedPost(pipelines + "/" + revision + "/approve",
                        session,
                        token)).andExpect(status().isOk());
                for (int attempt = 0; attempt < 2; attempt++) {
                    mvc.perform(authenticatedPost(catalog, session, token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(request.toString()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.version").value(version))
                        .andExpect(jsonPath("$.data.revisionId").value(revision));
                }
                request.put("projectId", "unrelated-project");
                mvc.perform(authenticatedPost(catalog, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request.toString())).andExpect(status().isConflict());
            }
            mvc.perform(get(catalog).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].recipeKey").value(key))
                .andExpect(jsonPath("$.data[0].version").value(2))
                .andExpect(jsonPath("$.data[1].version").value(1));
            mvc.perform(get(catalog + "/" + key + "/1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageStep").value("runtime"))
                .andExpect(jsonPath("$.data.stages[0].command").value("mkdir -p dist && echo 1 > dist/revision"))
                .andExpect(jsonPath("$.data.packageInfo").doesNotExist())
                .andExpect(jsonPath("$.data.serviceScript").doesNotExist());
            mvc.perform(get(catalog + "/" + key + "/3").session(session)).andExpect(status().isNotFound());
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_recipe_versions WHERE recipe_key = ?",
                key);
            jdbcTemplate.update("""
                DELETE FROM spk_build_pipeline_stages
                WHERE revision_id IN (SELECT id FROM spk_build_pipeline_revisions WHERE project_id = ?)
                """,
                projectId);
            jdbcTemplate.update("DELETE FROM spk_build_pipeline_revisions WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                projectId);
        }
    }

    private void saveAndApprovePipeline(String projectId,
        MockHttpSession session,
        Cookie token) throws Exception {
        String path = "/api/admin/builds/projects/" + projectId + "/pipelines";
        String request = """
        {"template":"python","upgradePolicy":{"paths":["data/*.db","config"],"healthPort":8123,"healthPath":"/ready","rules":{"checkPorts":[9001],"optionalPaths":["addons"],"versionField":"data.version","versionMode":"APPLICATION","healthStatuses":"200,204","conflictPackages":["OtherService"],"migrationMarker":"data/marker"}},"cleanupAfterUpgrade":true,"image":"sha256:%s","workDirectory":".",
         "artifactPath":"dist","packageInfo":"package=\\\"demo\\\"\\nversion=\\\"1.0-81\\\"\\narch=\\\"geminilake\\\"\\nos_min_ver=\\\"7.0-40000\\\"\\ndescription=\\\"Fixture\\\"\\ndescription_chs=\\\"用于群晖验收\\\"\\nmaintainer=\\\"SPK Platform\\\"","serviceScript":"#!/bin/sh","preUpgrade":"#!/bin/sh\\nexit 0"}
        """.formatted("a".repeat(64));
        for (String invalid : List.of(request.replace("9001", "65536"),
            request.replace("data/marker", "../marker"),
            request.replace("OtherService", "demo"),
            request.replace("200,204", "299-200"))) {
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040083"));
        }
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace("{\"template\"",
                        "{\"schemaVersion\":999,\"template\"")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));
        mvc.perform(post(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace("geminilake", "mips")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));
        mvc.perform(post(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace("7.0-40000", "7.0-39999")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040013"));
        MvcResult created = mvc
            .perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.approvedBy").isEmpty())
            .andExpect(jsonPath("$.data.schemaVersion").value(1))
            .andReturn();
        String revision = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String task = """
        {"projectId":"%s","commitSha":"0123456789abcdef0123456789abcdef01234567",
         "pipelineRevisionId":"%s","packageVersion":"1.0-2","applicationVersion":"2.0.0+custom.1"}
        """.formatted(projectId, revision);
        mvc.perform(post("/api/admin/builds")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(task))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040011"));
        mvc.perform(post(path + "/" + revision + "/approve")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.approvedBy").value("admin"));
        MvcResult enqueued = mvc
            .perform(post("/api/admin/builds")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(task))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.pipelineRevisionId").value(revision))
            .andExpect(jsonPath("$.data.applicationVersion").value("2.0.0+custom.1"))
            .andExpect(jsonPath("$.data.spkRevision").value("2"))
            .andExpect(jsonPath("$.data.image").value("sha256:" + "a".repeat(64)))
            .andReturn();
        String enqueuedId = JsonPath.read(enqueued.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(enqueuedId));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task.replace("2.0.0+custom.1", "2.0.0+custom.2")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040022"));
        String inferredPath = verifiesDefaultVersionConflicts(task,
            session,
            token);
        for (String action : List.of("cancel", "retry")) {
            mvc.perform(post("/api/admin/builds/" + enqueuedId + "/" + action)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pipelineRevisionId").value(revision))
                .andExpect(jsonPath("$.data.applicationVersion").value("2.0.0+custom.1"))
                .andExpect(jsonPath("$.data.packageVersion").value("1.0-2"));
        }
        mvc.perform(post("/api/worker/builds/claim").with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(post("/api/worker/builds/claim")
                .param("platformPipeline", "true")
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(post("/api/worker/builds/claim")
                .param("platformPipeline", "true")
                .param("spkVersionOverride", "true")
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        MvcResult claimed = mvc
            .perform(post("/api/worker/builds/claim")
                    .param("platformPipeline", "true")
                    .param("spkVersionOverride", "true")
                    .param("upgradeHooks", "true")
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.pipelineRevisionId").value(revision))
            .andExpect(jsonPath("$.data.task.applicationVersion").value("2.0.0+custom.1"))
            .andExpect(jsonPath("$.data.pipeline.id").value(revision))
            .andExpect(jsonPath("$.data.pipeline.schemaVersion").value(1))
            .andExpect(jsonPath("$.data.pipeline.artifactPath").value("dist"))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.paths[0]").value("data/*.db"))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.healthPort").value(8123))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.healthPath").value("/ready"))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.rules.checkPorts[0]").value(9001))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.rules.versionField").value("data.version"))
            .andExpect(jsonPath("$.data.pipeline.upgradePolicy.rules.conflictPackages[0]").value("OtherService"))
            .andExpect(jsonPath("$.data.pipeline.cleanupAfterUpgrade").value(true))
            .andExpect(jsonPath("$.data.pipeline.preUpgrade").value("#!/bin/sh\nexit 0"))
            .andExpect(jsonPath("$.data.packageVersion").value("1.0-2"))
            .andExpect(jsonPath("$.data.pipeline.approvedBy").value("admin"))
            .andReturn();
        String claimBody = claimed.getResponse().getContentAsString();
        String taskId = JsonPath.read(claimBody, "$.data.task.id");
        String leaseId = JsonPath.read(claimBody, "$.data.leaseId");
        String approvedInfo = JsonPath.read(claimBody,
            "$.data.pipeline.packageInfo");
        String effectiveInfo = approvedInfo.replace("version=\"1.0-81\"",
            "version=\"1.0-2\"");
        String finish = "/api/worker/builds/" + taskId + "/finish";
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "wrong.spk",
                        "application/octet-stream",
                        spk("1.0-91")))
                .param("leaseId", leaseId)
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010015"));
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE version = '1.0-91'",
                Integer.class));
        for (String mismatchedInfo : List.of(effectiveInfo.replace("package=\"demo\"",
                "package=\"another-package\""),
            effectiveInfo.replace("arch=\"geminilake\"", "arch=\"noarch\""),
            effectiveInfo.replace("maintainer=\"SPK Platform\"",
                "maintainer=\"Other publisher\""),
            "package=\"another-package\"\n" + effectiveInfo)) {
            mvc.perform(multipart(finish)
                    .file(new MockMultipartFile("file",
                            "unexpected-info.spk",
                            "application/octet-stream",
                            spkWithInfo(mismatchedInfo)))
                    .param("leaseId", leaseId)
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010021"));
        }
        // 即使 INFO 与审批修订一致，缺少完整升级助手也必须在写库前阻断。
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "missing-rehearsal.spk",
                        "application/octet-stream",
                        spkWithInfo(effectiveInfo)))
                .param("leaseId", leaseId)
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010050"));
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE version = '1.0-2'",
                Integer.class));
        MvcResult finished = mvc
            .perform(multipart(finish)
                    .file(new MockMultipartFile("file",
                            "correct.spk",
                            "application/octet-stream",
                            rehearsedSpk(effectiveInfo, "1.0-2")))
                    .param("leaseId", leaseId)
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("SUCCEEDED"))
            .andReturn();
        String artifactId = JsonPath.read(finished.getResponse().getContentAsString(),
            "$.data.artifactId");
        assertArtifactListMetadata(session, artifactId, "BUILD");
        mvc.perform(get("/api/admin/builds/artifacts/" + artifactId).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].pipelineRevisionId").value(revision))
            .andExpect(jsonPath("$.data[0].applicationVersion").value("2.0.0+custom.1"))
            .andExpect(jsonPath("$.data[0].spkRevision").value("2"))
            .andExpect(jsonPath("$.data[0].packageVersion").value("1.0-2"));
        verifiesDefaultVersionArtifact(inferredPath, session, token);
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(revision))
            .andExpect(jsonPath("$.data[0].template").value("python"))
            .andExpect(jsonPath("$.data[0].approvedBy").value("admin"));

        ObjectNode staged = (ObjectNode) objectMapper.readTree(request);
        staged.put("schemaVersion", 2);
        ObjectNode stage = staged.putArray("stages").addObject();
        stage.put("name", "准备 Maven 依赖");
        stage.put("image", "sha256:" + "a".repeat(64));
        stage.put("workDirectory", ".");
        stage.put("artifactPath", "prepared");
        stage.put("command", "mkdir -p prepared");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(staged.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].name").value("准备 Maven 依赖"))
            .andExpect(jsonPath("$.data.schemaVersion").value(2))
            .andExpect(jsonPath("$.data.stages[0].executor").value("shell"));

        stage.put("name", "准备\n伪造日志");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(staged.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));

        staged.remove("schemaVersion");
        stage.put("name", "准备资源");
        stage.put("executor", "unknown");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(staged.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));

        stage.put("executor", "python");
        stage.put("command",
            "from pathlib import Path\nPath('prepared').mkdir()");
        MvcResult pythonRevision = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(staged.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(3))
            .andExpect(jsonPath("$.data.stages[0].executor").value("python"))
            .andReturn();
        String pythonId = JsonPath.read(pythonRevision.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + pythonId + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].executor").value("python"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task.replace(revision, pythonId).replace("1.0-2", "1.0-3")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));

        assertNull(buildTaskService.claim(true,
                true,
                2,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto pythonClaim = buildTaskService.claim(true,
            true,
            3,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(pythonClaim);
        assertEquals(pythonId, pythonClaim.pipeline().id());
        assertEquals("python",
            pythonClaim.pipeline().stages().getFirst().executor());
        buildTaskService.finish(pythonClaim.task().id(),
            pythonClaim.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:0", "custom-stage-1:0"),
            null,
            null,
            null,
            null,
            null);

        ObjectNode stepsPipeline = (ObjectNode) objectMapper.readTree(request);
        stepsPipeline.remove(List.of("template", "image", "workDirectory", "artifactPath"));
        stepsPipeline.put("packageStep", "assemble");
        ObjectNode first = stepsPipeline.putArray("stages").addObject();
        first.put("stepKey", "resources");
        first.put("name", "准备资源");
        first.put("executor", "shell");
        first.put("command", "mkdir -p prepared");
        first.put("image", "sha256:" + "a".repeat(64));
        first.put("workDirectory", ".");
        first.put("artifactPath", "prepared");
        ObjectNode second = first.deepCopy();
        second.put("stepKey", "assemble");
        second.put("name", "生成部署目录");
        second.put("executor", "python-script");
        second.put("command", "from pathlib import Path\nPath('dist').mkdir()");
        second.put("artifactPath", "dist");
        second.put("image", "sha256:" + "b".repeat(64));
        stepsPipeline.withArray("stages").add(second);

        second.putArray("inputSteps").add("assemble");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));
        second.putArray("inputSteps").add("resources");
        stepsPipeline.put("packageStep", "missing");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());

        stepsPipeline.put("packageStep", "assemble");
        MvcResult createdSteps = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(4))
            .andExpect(jsonPath("$.data.image").value("sha256:" + "b".repeat(64)))
            .andReturn();
        String stepsId = JsonPath.read(createdSteps.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + stepsId + "/approve", session, token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageStep").value("assemble"))
            .andExpect(jsonPath("$.data.stages[1].inputSteps[0]").value("resources"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task.replace(revision, stepsId).replace("1.0-2", "1.0-4")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));

        assertNull(buildTaskService.claim(true,
                true,
                3,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto stepClaim = buildTaskService.claim(true,
            true,
            4,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(stepClaim);
        assertEquals(stepsId, stepClaim.pipeline().id());
        assertEquals("assemble", stepClaim.pipeline().packageStep());
        assertEquals(List.of("resources"),
            stepClaim.pipeline().stages().getLast().inputSteps());
        buildTaskService.finish(stepClaim.task().id(),
            stepClaim.leaseId(),
            null,
            "custom-stage-2",
            List.of("claimed:0",
                "fetch-source:1",
                "custom-stage-1:2",
                "custom-stage-2:3"),
            null,
            null,
            null,
            null,
            null);

        ObjectNode buildkitPipeline = stepsPipeline.deepCopy();
        ((ObjectNode) buildkitPipeline.withArray("stages").get(0)).put("executor",
            "buildkit-shell");
        String buildkitRevision = JsonPath.read(mvc
                .perform(authenticatedPost(path, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(buildkitPipeline.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.schemaVersion").value(14))
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + buildkitRevision + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].executor").value("buildkit-shell"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task
                        .replace(revision, buildkitRevision)
                        .replace("1.0-2", "1.0-14"))).andExpect(status().isOk());
        assertNull(buildTaskService.claim(true,
                true,
                13,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto buildkitClaim = buildTaskService.claim(true,
            true,
            14,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(buildkitClaim);
        assertEquals("buildkit-shell",
            buildkitClaim.pipeline().stages().getFirst().executor());
        buildTaskService.finish(buildkitClaim.task().id(),
            buildkitClaim.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
            null,
            null,
            null,
            null,
            null);

        ObjectNode testStep = stepsPipeline.withArray("stages").addObject();
        testStep.put("stepKey", "verify");
        testStep.put("name", "验证部署物");
        testStep.put("executor", "test-shell");
        testStep.put("command", "test -d /stage-inputs/assemble/dist");
        testStep.put("image", second.get("image").asText());
        testStep.put("workDirectory", ".");
        testStep.put("artifactPath", "unexpected");
        testStep.putArray("inputSteps").add("assemble");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        testStep.put("artifactPath", "");
        stepsPipeline.put("packageStep", "verify");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        stepsPipeline.put("packageStep", "assemble");
        ObjectNode afterTest = first.deepCopy();
        afterTest.put("stepKey", "after-test");
        afterTest.putArray("inputSteps").add("verify");
        stepsPipeline.withArray("stages").add(afterTest);
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        stepsPipeline.withArray("stages").remove(3);
        MvcResult createdTestPipeline = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(7))
            .andReturn();
        String testPipelineId = JsonPath.read(createdTestPipeline.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + testPipelineId + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[2].executor").value("test-shell"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task
                        .replace(revision, testPipelineId)
                        .replace("1.0-2", "1.0-6"))).andExpect(status().isOk());
        assertNull(buildTaskService.claim(true,
                true,
                6,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto testClaim = buildTaskService.claim(true,
            true,
            7,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(testClaim);
        assertEquals("test-shell",
            testClaim.pipeline().stages().getLast().executor());
        buildTaskService.finish(testClaim.task().id(),
            testClaim.leaseId(),
            null,
            "custom-stage-3",
            List.of("claimed:0",
                "fetch-source:1",
                "custom-stage-1:2",
                "custom-stage-2:3",
                "custom-stage-3:4",
                "attempt-end:5"),
            null,
            null,
            null,
            null,
            null);
        mvc.perform(get("/api/admin/builds/" + testClaim.task().id() + "/phases").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[4].executor").value("test-shell"))
            .andExpect(jsonPath("$.data[4].state").value("FAILED"));
        verifiesAutomaticPublicationGates(projectId,
            testPipelineId,
            session,
            token);

        first.put("dependencyArchiveSha256", "invalid");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        String dependencyDigest = "c".repeat(64);
        first.put("dependencyArchiveSha256", dependencyDigest);
        MvcResult createdPinnedPipeline = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(8))
            .andReturn();
        String pinnedPipelineId = JsonPath.read(createdPinnedPipeline.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + pinnedPipelineId + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].dependencyArchiveSha256").value(dependencyDigest))
            .andExpect(jsonPath("$.data.stages[2].executor").value("test-shell"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task
                        .replace(revision, pinnedPipelineId)
                        .replace("1.0-2", "1.0-9"))).andExpect(status().isOk());
        assertNull(buildTaskService.claim(true,
                true,
                7,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto pinnedClaim = buildTaskService.claim(true,
            true,
            8,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(pinnedClaim);
        assertEquals(pinnedPipelineId, pinnedClaim.pipeline().id());
        assertEquals(dependencyDigest,
            pinnedClaim.pipeline().stages().getFirst().dependencyArchiveSha256());
        assertEquals("test-shell",
            pinnedClaim.pipeline().stages().getLast().executor());
        buildTaskService.finish(pinnedClaim.task().id(),
            pinnedClaim.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
            null,
            null,
            null,
            null,
            null);
        first.put("executor", "pnpm");
        first.put("command", "compile --silent");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));
        first.put("command", "compile:release");
        MvcResult createdNodePipeline = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(9))
            .andReturn();
        String nodePipelineId = JsonPath.read(createdNodePipeline.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + nodePipelineId + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].command").value("compile:release"))
            .andExpect(jsonPath("$.data.stages[0].dependencyArchiveSha256").value(dependencyDigest));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task
                        .replace(revision, nodePipelineId)
                        .replace("1.0-2", "1.0-10"))).andExpect(status().isOk());
        assertNull(buildTaskService.claim(true,
                true,
                8,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto nodeClaim = buildTaskService.claim(true,
            true,
            9,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(nodeClaim);
        assertEquals(nodePipelineId, nodeClaim.pipeline().id());
        assertEquals("compile:release",
            nodeClaim.pipeline().stages().getFirst().command());
        buildTaskService.finish(nodeClaim.task().id(),
            nodeClaim.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
            null,
            null,
            null,
            null,
            null);
        stepsPipeline.put("payloadIconPath", "../logo.png");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        stepsPipeline.put("payloadIconPath", "public/logo.png");
        MvcResult iconRevision = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.schemaVersion").value(10))
            .andExpect(jsonPath("$.data.packageIconSource").value("PAYLOAD"))
            .andExpect(jsonPath("$.data.payloadIconPath").value("public/logo.png"))
            .andReturn();
        String iconPipelineId = JsonPath.read(iconRevision.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + iconPipelineId + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.payloadIconPath").value("public/logo.png"));
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task
                        .replace(revision, iconPipelineId)
                        .replace("1.0-2", "1.0-11"))).andExpect(status().isOk());
        assertNull(buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto iconClaim = buildTaskService.claim(true,
            true,
            10,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(iconClaim);
        assertEquals(iconPipelineId, iconClaim.pipeline().id());
        assertEquals("payload:public/logo.png", iconClaim.packageIcon());
        buildTaskService.finish(iconClaim.task().id(),
            iconClaim.leaseId(),
            null,
            "render-icon",
            List.of("claimed:0",
                "fetch-source:1",
                "custom-stage-1:2",
                "custom-stage-2:3",
                "custom-stage-3:4",
                "render-icon:5",
                "attempt-end:6"),
            null,
            null,
            null,
            null,
            null);
        stepsPipeline.remove("payloadIconPath");
        first.put("executor", "shell");
        first.put("command", "mkdir -p prepared");
        first.remove("dependencyArchiveSha256");
        stepsPipeline.withArray("stages").remove(2);

        jdbcTemplate.update("UPDATE upstream_projects SET deployment_policy = 'CONTAINER_ALLOWED' WHERE id = ?",
            projectId);
        stepsPipeline.put("packageInfo",
            stepsPipeline.get("packageInfo").asText() +
                "\ninstall_dep_packages=\"ContainerManager>=1432\"");
        second.put("executor", "compose");
        second.put("command", "");
        second.put("artifactPath", "input:resources/../compose.yaml");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));

        second.put("artifactPath", "input:resources/compose.yaml");
        second.putArray("inputSteps");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(stepsPipeline.toString()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040009"));

        second.putArray("inputSteps").add("resources");
        ObjectNode bundled = stepsPipeline.deepCopy();
        String composeInfo = stepsPipeline.get("packageInfo").asText();
        for (String invalid : List.of("ContainerManager",
            "ContainerManager>=999",
            "ContainerManager>=1431",
            "ContainerManager>=1431.9",
            "ContainerManager<1500",
            "ContainerManager=1500",
            "containermanager>=1500",
            "OtherContainerManager>=1500",
            "ContainerManager-addon>=1500",
            "ContainerManager>=1432:ContainerManager>=1400",
            "ContainerManager>=" + "9".repeat(97),
            "ContainerManager>=1500beta")) {
            stepsPipeline.put("packageInfo",
                composeInfo.replace("ContainerManager>=1432", invalid));
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString())).andExpect(status().isBadRequest());
        }
        String stricter = composeInfo.replace("ContainerManager>=1432",
            "Python3:ContainerManager>=1500");
        stepsPipeline.put("packageInfo", stricter);
        ObjectNode prepare = (ObjectNode) bundled.withArray("stages").get(0);
        prepare.put("executor", "buildkit-shell");
        prepare.put("command",
            "# sspks-cache=project\npython3 -I /sspks-compose.py docker-compose.yml " +
                "a".repeat(64));
        prepare.put("artifactPath", "sspks-bundle");
        ObjectNode bundle = (ObjectNode) bundled.withArray("stages").get(1);
        bundle.put("artifactPath", "input:resources/sspks-bundle/compose.yaml");
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bundled.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.template").value("compose"))
            .andExpect(jsonPath("$.data.schemaVersion").value(14))
            .andExpect(jsonPath("$.data.artifactPath").value("input:resources/sspks-bundle/compose.yaml"));
        MvcResult createdCompose = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(stepsPipeline.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.template").value("compose"))
            .andExpect(jsonPath("$.data.schemaVersion").value(5))
            .andExpect(jsonPath("$.data.packageInfoSource").value(stricter))
            .andExpect(jsonPath("$.data.artifactPath").value("input:resources/compose.yaml"))
            .andReturn();
        String composeId = JsonPath.read(createdCompose.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + composeId + "/approve",
                session,
                token)).andExpect(status().isOk());
        mvc.perform(authenticatedPost("/api/admin/builds", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(task.replace(revision, composeId).replace("1.0-2", "1.0-5")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        assertNull(buildTaskService.claim(true,
                true,
                4,
                true,
                true,
                true,
                true,
                WorkerLease.LOCAL_ACCOUNT));
        BuildClaimDto composeClaim = buildTaskService.claim(true,
            true,
            5,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
        assertNotNull(composeClaim);
        assertEquals(composeId, composeClaim.pipeline().id());
        buildTaskService.finish(composeClaim.task().id(),
            composeClaim.leaseId(),
            null,
            "custom-stage-2",
            List.of("claimed:0",
                "fetch-source:1",
                "custom-stage-1:2",
                "custom-stage-2:3"),
            null,
            null,
            null,
            null,
            null);
    }

    private void verifiesAutomaticPublicationGates(String projectId,
        String pipeline,
        MockHttpSession session,
        Cookie token) throws Exception {
        String target = "7.4-90080";
        UpstreamCheckDto candidate = upstreamProjectService.latestCheck(projectId);
        List<String> prefix = List.of("claimed:0",
            "fetch-source:1",
            "custom-stage-1:2",
            "custom-stage-2:3");
        List<List<String>> scenarios = List.of(List.of("custom-stage-3:4", "assemble-spk:5", "upload-spk:7"),
            List.of("assemble-spk:5", "validate-spk:6", "upload-spk:7"),
            List.of("custom-stage-3:4",
                "assemble-spk:5",
                "validate-spk:6",
                "upload-spk:7"));
        try {
            for (int index = 0; index < scenarios.size(); index++) {
                String versionBase = "31." + index;
                buildAutomationService.save(projectId,
                    new BuildAutomationDto(true,
                        pipeline,
                        versionBase,
                        1,
                        target,
                        true,
                        false),
                    true);
                buildAutomationService.queue(projectId, candidate);
                BuildClaimDto claim = buildTaskService.claim(true,
                    true,
                    7,
                    true,
                    true,
                    true,
                    true,
                    WorkerLease.LOCAL_ACCOUNT);
                assertNotNull(claim);
                String version = versionBase + "-1";
                assertEquals(version, claim.packageVersion());
                String info = claim
                    .pipeline()
                    .packageInfo()
                    .replace("version=\"1.0-81\"",
                        "version=\"" + version + "\"");
                List<String> trace = Stream.concat(prefix.stream(),
                    scenarios.get(index).stream()).toList();
                BuildTaskDto successful = buildTaskService.finish(claim.task().id(),
                    claim.leaseId(),
                    null,
                    null,
                    trace,
                    null,
                    null,
                    null,
                    null,
                    new MockMultipartFile("file",
                        "demo.spk",
                        "application/octet-stream",
                        rehearsedSpk(info, version)));
                String artifactId = successful.artifactId();
                assertNotNull(artifactId);
                String artifactPath = "/api/admin/packages/" + artifactId;
                SpkArtifactDto artifact = packageStore.find(artifactId, false);
                buildAutomationService.queue(projectId, candidate);
                assertEquals("DRAFT",
                    packageStore.find(artifactId, false).getState());
                mvc.perform(authenticatedPost(artifactPath + "/runtime-checks",
                        session,
                        token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"sha256":"%s","firmware":"%s","result":"PASSED","notes":"自动发布验证门槛"}
                            """.formatted(artifact.getSha256(), target))).andExpect(status().isOk());
                buildAutomationService.queue(projectId, candidate);
                boolean allChecksPassed = index == scenarios.size() - 1;
                assertEquals(allChecksPassed ? "PUBLISHED" : "DRAFT",
                    packageStore.find(artifactId, false).getState());
                if (allChecksPassed) {
                    mvc.perform(dsmQuery()).andExpect(jsonPath("$.packages[0].version").value(version));
                    mvc.perform(authenticatedPost(artifactPath + "/unlist",
                            session,
                            token)).andExpect(status().isOk());
                }
            }
        } finally {
            buildAutomationService.save(projectId,
                new BuildAutomationDto(false, null, null, 1, null, null, null),
                false);
        }
    }

    private void enqueueBuild(String projectId,
        MockHttpSession session,
        Cookie token) throws Exception {
        String path = "/api/admin/builds";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        String commit = "0123456789abcdef0123456789abcdef01234567";
        String image = "sha256:" + "a".repeat(64);
        String request = """
        {"projectId":"%s","commitSha":"%s","image":"%s"}
        """.formatted(projectId, commit, image);
        String firstId = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            MvcResult result = mvc
                .perform(post(path)
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commitSha").value(commit))
                .andExpect(jsonPath("$.data.applicationVersion").value("v2.0.0"))
                .andExpect(jsonPath("$.data.repository").value("https://github.com/SampleOwner/library-demo"))
                .andExpect(jsonPath("$.data.state").value("QUEUED"))
                .andReturn();
            String id = JsonPath.read(result.getResponse().getContentAsString(),
                "$.data.id");
            if (firstId == null) {
                firstId = id;
            } else {
                assertEquals(firstId, id);
            }
        }
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(post(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace(commit, "b".repeat(40))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040002"));
        String workerPath = "/api/worker/builds";
        String workerPassword = "0123456789abcdef".repeat(4);
        mvc.perform(post(workerPath + "/claim").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(post(workerPath + "/claim").with(httpBasic("admin", "local-test-password"))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(httpBasic("spk-worker", workerPassword))).andExpect(status().isUnauthorized());
        MvcResult claimed = mvc
            .perform(post(workerPath + "/claim")
                    .param("heartbeat", "true")
                    .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(firstId))
            .andExpect(jsonPath("$.data.task.state").value("RUNNING"))
            .andReturn();
        String leaseId = JsonPath.read(claimed.getResponse().getContentAsString(),
            "$.data.leaseId");
        mvc.perform(post(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace(image, "sha256:" + "c".repeat(64)))).andExpect(status().isOk());
        mvc.perform(post(workerPath + "/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
        String heartbeat = workerPath + "/" + firstId + "/heartbeat";
        mvc.perform(post(heartbeat).param("leaseId", leaseId).session(session)).andExpect(status().isUnauthorized());
        mvc.perform(post(heartbeat)
                .param("leaseId", "invalid")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isConflict());
        long hardUntil = Instant.now().toEpochMilli() + 45000;
        jdbcTemplate.update("UPDATE spk_build_heartbeats SET hard_until = ? WHERE task_id = ?",
            hardUntil,
            firstId);
        mvc.perform(post(heartbeat)
                .param("leaseId", leaseId)
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isOk());
        assertEquals(hardUntil,
            jdbcTemplate.queryForObject("SELECT lease_until FROM spk_build_tasks WHERE id = ?",
                Long.class,
                firstId));
        assertNotNull(jdbcTemplate.queryForObject("SELECT heartbeat_at FROM spk_build_heartbeats WHERE task_id = ?",
                Long.class,
                firstId));
        String progress = path + "/" + firstId + "/progress";
        mvc.perform(get(progress)).andExpect(status().isUnauthorized());
        mvc.perform(get(progress).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.state").value("RUNNING"))
            .andExpect(jsonPath("$.data.phase").isEmpty());
        mvc.perform(post(heartbeat)
                .param("leaseId", leaseId)
                .param("phase", "build-spk")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isOk());
        mvc.perform(post(heartbeat)
                .param("leaseId", "invalid")
                .param("phase", "upload-spk")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isConflict());
        mvc.perform(post(heartbeat)
                .param("leaseId", leaseId)
                .param("phase", "unsupported-stage")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isBadRequest());
        mvc.perform(get(progress).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.phase").value("build-spk"));
        String finish = workerPath + "/" + firstId + "/finish";
        mvc.perform(post(finish)
                .param("leaseId", "invalid")
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040003"));
        mvc.perform(post(finish)
                .param("leaseId", leaseId)
                .param("recipeSha256", "invalid")
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040007"));
        mvc.perform(post(finish)
                .param("leaseId", leaseId)
                .param("phaseTrace", "claimed:4", "fetch-source:3")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isBadRequest());
        mvc.perform(multipart(finish)
                .file(new MockMultipartFile("file",
                        "build.spk",
                        "application/octet-stream",
                        spk("9.0-1")))
                .param("leaseId", leaseId)
                .param("actualImageId", "sha256:" + "0".repeat(64))
                .param("actualImagePlatform", "linux/amd64")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isBadRequest());
        String recipeDigest = "b".repeat(64);
        byte[] archive = gzipLog("early output\n" + "x".repeat(300_000) + "\nlast output");
        MvcResult finished = mvc
            .perform(multipart(finish)
                    .file(new MockMultipartFile("file",
                            "build.spk",
                            "application/octet-stream",
                            spk("9.0-1")))
                    .file(new MockMultipartFile("buildLog",
                            "build.log",
                            "text/plain",
                            "fixture build output\n".getBytes(StandardCharsets.UTF_8)))
                    .file(new MockMultipartFile("archiveLog",
                            "build-output.log.gz",
                            "application/gzip",
                            archive))
                    .param("leaseId", leaseId)
                    .param("recipeSha256", recipeDigest)
                    .param("actualImageId", image)
                    .param("actualImagePlatform", "linux/amd64")
                    .param("phaseTrace",
                        "claimed:0",
                        "fetch-source:3",
                        "build-spk:50",
                        "assemble-spk:85",
                        "validate-spk:100",
                        "upload-spk:110")
                    .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.artifactId").isNotEmpty())
            .andReturn();
        String artifactId = JsonPath.read(finished.getResponse().getContentAsString(),
            "$.data.artifactId");
        mvc.perform(get(progress).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.task.artifactId").value(artifactId))
            .andExpect(jsonPath("$.data.phase").isEmpty());
        mvc.perform(post(heartbeat)
                .param("leaseId", leaseId)
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isConflict());
        String tracePath = path + "/" + firstId + "/phases";
        mvc.perform(get(tracePath)).andExpect(status().isUnauthorized());
        MvcResult trace = mvc
            .perform(get(tracePath).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[*].stage").value(contains("claimed",
                        "fetch-source",
                        "build-spk",
                        "assemble-spk",
                        "validate-spk",
                        "upload-spk")))
            .andExpect(jsonPath("$.data[5].elapsedMillis").value(110))
            .andExpect(jsonPath("$.data[2].durationMillis").value(35))
            .andExpect(jsonPath("$.data[4].durationMillis").value(10))
            .andExpect(jsonPath("$.data[5].durationMillis").isEmpty())
            .andExpect(jsonPath("$.data[5].state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data[0].leaseId").doesNotExist())
            .andReturn();
        String attemptId = JsonPath.read(trace.getResponse().getContentAsString(),
            "$.data[0].attemptId");
        String logsPath = path + "/" + firstId + "/logs";
        mvc.perform(get(logsPath)).andExpect(status().isUnauthorized());
        mvc.perform(get(logsPath).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].attemptId").value(attemptId))
            .andExpect(jsonPath("$.data[0].output").value("fixture build output\n"))
            .andExpect(jsonPath("$.data[0].phaseOutputs").isEmpty())
            .andExpect(jsonPath("$.data[0].archiveAvailable").value(true));
        String archivePath = logsPath + "/" + attemptId + "/download";
        mvc.perform(get(archivePath)).andExpect(status().isUnauthorized());
        mvc.perform(get(archivePath).session(session))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/gzip"))
            .andExpect(content().bytes(archive));
        mvc.perform(get(path + "/wrong-task/logs/" + attemptId + "/download").session(session)).andExpect(status().isNotFound());
        String origins = path + "/artifacts/" + artifactId;
        mvc.perform(get(origins)).andExpect(status().isUnauthorized());
        mvc.perform(get(origins).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].id").value(firstId))
            .andExpect(jsonPath("$.data[0].commitSha").value(commit))
            .andExpect(jsonPath("$.data[0].image").value(image))
            .andExpect(jsonPath("$.data[0].actualImageId").value(image))
            .andExpect(jsonPath("$.data[0].actualImagePlatform").value("linux/amd64"))
            .andExpect(jsonPath("$.data[0].recipeSha256").value(recipeDigest));
        mvc.perform(post(path + "/" + firstId + "/retry")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isConflict());
        MvcResult failedClaim = mvc
            .perform(post(workerPath + "/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andReturn();
        String failedId = JsonPath.read(failedClaim.getResponse().getContentAsString(),
            "$.data.task.id");
        String failedLease = JsonPath.read(failedClaim.getResponse().getContentAsString(),
            "$.data.leaseId");
        mvc.perform(post(path + "/" + firstId + "/cancel")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040006"));
        String failedFinish = workerPath + "/" + failedId + "/finish";
        mvc.perform(multipart(failedFinish)
                .file(new MockMultipartFile("file",
                        "invalid.spk",
                        "application/octet-stream",
                        new byte[] { 42 }))
                .param("leaseId", failedLease)
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0010001"));
        mvc.perform(post(failedFinish)
                .param("leaseId", failedLease)
                .param("failureStage", "unexpected-stage")
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040008"));
        mvc.perform(post(failedFinish)
                .param("leaseId", failedLease)
                .param("failureStage", "assemble-spk")
                .param("phaseTrace",
                    "claimed:0",
                    "fetch-source:10",
                    "build-spk:50",
                    "assemble-spk:80")
                .param("phaseEndMillis", "79")
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040015"));
        mvc.perform(multipart(failedFinish)
                .file(new MockMultipartFile("buildLog",
                        "build-stage-logs.json",
                        "application/json",
                        "{\"upload-spk\":\"unexpected output\"}".getBytes(StandardCharsets.UTF_8)))
                .param("leaseId", failedLease)
                .param("failureStage", "assemble-spk")
                .param("phaseTrace",
                    "claimed:0",
                    "fetch-source:10",
                    "build-spk:50",
                    "assemble-spk:80")
                .param("phaseEndMillis", "116")
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isBadRequest());
        String stageImage = "sha256:" + "a".repeat(64);
        String summary = """
        [dependency-summary] [{"origin":"registry.npmjs.org","source":"@official","proxy":"@direct","requests":2,"successes":1,"transient":1,"bytes":512,"elapsedMillis":90,"cooling":false}]
        """;
        String stageReport = """
        {
            "phaseOutputs": {"claimed": %s, "build-spk": "built application", "assemble-spk": "failed to assemble"},
            "phaseImages": {"build-spk": {"actualImageId": "%s", "actualImagePlatform": "linux/amd64"}}
        }
        """.formatted(objectMapper.writeValueAsString(summary), stageImage);
        mvc.perform(multipart(failedFinish)
                .file(new MockMultipartFile("buildLog",
                        "build-stage-report.json",
                        "application/json",
                        stageReport.getBytes(StandardCharsets.UTF_8)))
                .param("leaseId", failedLease)
                .param("failureStage", "assemble-spk")
                .param("phaseTrace",
                    "claimed:0",
                    "fetch-source:10",
                    "build-spk:50",
                    "assemble-spk:80")
                .param("phaseEndMillis", "116")
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("FAILED"));
        mvc.perform(get("/api/admin/platform/settings/dependency-sources").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.activity[0].transfers[0].successes").value(1))
            .andExpect(jsonPath("$.data.activity[0].transfers[0].transient").value(1));
        String failureStagePath =
            "$.data[?(@.id == '" + failedId + "')].failureStage";
        MvcResult failedTasks = mvc
            .perform(get(path).session(session))
            .andExpect(status().isOk())
            .andReturn();
        assertEquals(List.of("assemble-spk"),
            JsonPath.read(failedTasks.getResponse().getContentAsString(),
                failureStagePath));
        mvc.perform(post(path + "/" + failedId + "/retry")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"))
            .andExpect(jsonPath("$.data.commitSha").value(commit));
        mvc.perform(post(failedFinish)
                .param("leaseId", failedLease)
                .with(httpBasic("spk-worker", workerPassword))).andExpect(status().isConflict());
        MvcResult claimedRetry = mvc
            .perform(post(workerPath + "/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(failedId))
            .andReturn();
        String retryLease = JsonPath.read(claimedRetry.getResponse().getContentAsString(),
            "$.data.leaseId");
        mvc.perform(post(failedFinish)
                .param("leaseId", retryLease)
                .with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("FAILED"));
        mvc.perform(get(path + "/" + failedId + "/phases").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(4))
            .andExpect(jsonPath("$.data[2].state").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data[2].durationMillis").value(30))
            .andExpect(jsonPath("$.data[3].state").value("FAILED"))
            .andExpect(jsonPath("$.data[3].durationMillis").value(36));
        mvc.perform(get(path + "/" + failedId + "/logs").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].phaseOutputs['build-spk']").value("built application"))
            .andExpect(jsonPath("$.data[0].phaseImages['build-spk'].actualImageId").value(stageImage))
            .andExpect(jsonPath("$.data[0].phaseImages['build-spk'].actualImagePlatform").value("linux/amd64"))
            .andExpect(jsonPath("$.data[0].phaseOutputs['assemble-spk']").value("failed to assemble"));
        jdbcTemplate.update("INSERT INTO spk_build_attempt_logs (task_id, attempt_id, output) VALUES (?, ?, ?)",
            firstId,
            UUID.randomUUID().toString(),
            "legacy output without a finish time");
        jdbcTemplate.update("UPDATE spk_build_attempt_phases SET finished_at = ? WHERE attempt_id = ? AND position = -1",
            "2001-01-01T00:00:00Z",
            attemptId);
        buildLogRetention.expire();
        mvc.perform(get(logsPath).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].output").value("legacy output without a finish time"));
        mvc.perform(get(archivePath).session(session)).andExpect(status().isNotFound());
        mvc.perform(get(tracePath).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[5].state").value("SUCCEEDED"));
        mvc.perform(get(progress).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.artifactId").value(artifactId));
        mvc.perform(get(path + "/" + failedId + "/logs").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].phaseOutputs['assemble-spk']").value("failed to assemble"));
        MvcResult legacyWorkerTasks = mvc
            .perform(get(path).session(session))
            .andExpect(status().isOk())
            .andReturn();
        List<String> stageAfterRetry = JsonPath.read(legacyWorkerTasks.getResponse().getContentAsString(),
            failureStagePath);
        assertEquals(1, stageAfterRetry.size());
        assertEquals(null, stageAfterRetry.getFirst());
        mvc.perform(post(path + "/" + failedId + "/retry")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isOk());
        mvc.perform(post(workerPath + "/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(failedId));
        assertEquals(1,
            jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until = 0 WHERE id = ?",
                failedId));
        MvcResult expiredTasks = mvc
            .perform(get(path).session(session))
            .andExpect(status().isOk())
            .andReturn();
        assertEquals(List.of("TIMED_OUT"),
            JsonPath.read(expiredTasks.getResponse().getContentAsString(),
                "$.data[?(@.id == '" + failedId + "')].state"));
        mvc.perform(post(path + "/" + failedId + "/retry")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        mvc.perform(post(path + "/" + failedId + "/cancel")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("CANCELLED"));
        mvc.perform(post(workerPath + "/claim").with(httpBasic("spk-worker", workerPassword)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void runningBuildRequiresCancellationAcknowledgementAndRejectsLateArtifacts() throws Exception {
        String workerPassword = "0123456789abcdef".repeat(4);
        String project = "cancellation-fixture";
        String id = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
        String next = "bbbbbbbb-bbbb-4ccc-8ddd-eeeeeeeeeeee";
        String admin = "/api/admin/builds";
        String worker = "/api/worker/builds";
        String insert = """
        INSERT INTO spk_build_tasks
            (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
        VALUES (?, ?, 'https://github.com/example/cancel-fixture', 'BRANCH', 'main',
            ?, ?, 'QUEUED', ?)
        """;
        jdbcTemplate.update(insert,
            id,
            project,
            "a".repeat(40),
            "sha256:" + "b".repeat(64),
            Instant.now().minusSeconds(120).toString());
        jdbcTemplate.update(insert,
            next,
            project,
            "c".repeat(40),
            "sha256:" + "b".repeat(64),
            Instant.now().minusSeconds(60).toString());
        try {
            MockHttpSession session = login();
            Cookie token = csrfCookie();
            MvcResult claimed = mvc
                .perform(post(worker + "/claim")
                        .param("heartbeat", "true")
                        .with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.task.id").value(id))
                .andReturn();
            String lease = JsonPath.read(claimed.getResponse().getContentAsString(),
                "$.data.leaseId");
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(post(admin + "/" + id + "/cancel")
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.state").value("CANCELLING"));
            }
            mvc.perform(get(admin + "/history")
                    .session(session)
                    .param("projectId", project)
                    .param("state", "CANCELLING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(id))
                .andExpect(jsonPath("$.data.total").value(1));
            mvc.perform(post(admin + "/" + id + "/retry")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isConflict());
            mvc.perform(post(worker + "/claim").with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(post(worker + "/" + id + "/heartbeat")
                    .param("leaseId", lease)
                    .with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0040003"));
            mvc.perform(multipart(worker + "/" + id + "/finish")
                    .file(new MockMultipartFile("file",
                            "late.spk",
                            "application/octet-stream",
                            new byte[] { 42 }))
                    .param("leaseId", lease)
                    .with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0040003"));
            byte[] archive = gzipLog("stopped output");
            mvc.perform(multipart(worker + "/" + id + "/finish")
                    .file(new MockMultipartFile("archiveLog",
                            "invalid.gz",
                            "application/gzip",
                            new byte[] { 42 }))
                    .param("leaseId", lease)
                    .with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0040024"));
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(multipart(worker + "/" + id + "/finish")
                        .file(new MockMultipartFile("archiveLog",
                                "build-output.log.gz",
                                "application/gzip",
                                archive))
                        .param("leaseId", lease)
                        .with(httpBasic("spk-worker", workerPassword)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.state").value("CANCELLED"))
                    .andExpect(jsonPath("$.data.artifactId").isEmpty());
            }
            mvc.perform(get(admin + "/" + id + "/logs").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].archiveAvailable").value(true));
            mvc.perform(get(admin + "/" + id + "/logs/" + lease + "/download").session(session))
                .andExpect(status().isOk())
                .andExpect(content().bytes(archive));
            assertEquals(1,
                jdbcTemplate.update("""
                    UPDATE spk_build_attempt_phases SET finished_at = ?
                    WHERE attempt_id = ? AND position = -1 AND stage = 'attempt-cancelled'
                    """,
                    "2001-01-01T00:00:00Z",
                    lease));
            buildLogRetention.expire();
            mvc.perform(get(admin + "/" + id + "/logs/" + lease + "/download").session(session)).andExpect(status().isNotFound());
            mvc.perform(post(worker + "/claim").with(httpBasic("spk-worker", workerPassword)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.task.id").value(next));
            mvc.perform(post(admin + "/" + next + "/cancel")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("CANCELLING"));
            jdbcTemplate.update("UPDATE spk_build_tasks SET lease_until = 0 WHERE id = ?",
                next);
            mvc.perform(get(admin + "/history")
                    .session(session)
                    .param("projectId", project)
                    .param("state", "CANCELLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
            mvc.perform(post(admin + "/" + next + "/retry")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("QUEUED"));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE project_id = ?",
                project);
        }
    }

    private static byte[] gzipLog(String input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    @Test
    void estimatesOnlyCallsWithMatchingRatesAndCompleteUsage() throws Exception {
        String project = UUID.randomUUID().toString();
        String commit = "4".repeat(40);
        String path =
            "/api/admin/upstream/projects/" + project + "/recipe-calls";
        try {
            jdbcTemplate.batchUpdate("""
                INSERT INTO spk_ai_recipe_calls
                    (id, project_id, commit_sha, provider, model, started_at, elapsed_millis,
                     status, prompt_tokens, completion_tokens)
                VALUES (?, ?, ?, ?, ?, ?, 1, 'SUCCEEDED', ?, ?)
                """,
                List.<Object[]>of(new Object[] {
                        project + "-rated",
                        project,
                        commit,
                        "Rated fixture",
                        "fixture-model",
                        4,
                        1000,
                        250,
                    },
                    new Object[] {
                        project + "-free",
                        project,
                        commit,
                        "Free fixture",
                        "fixture-model",
                        3,
                        18,
                        27,
                    },
                    new Object[] {
                        project + "-missing",
                        project,
                        commit,
                        "Rated fixture",
                        "fixture-model",
                        2,
                        1000,
                        null,
                    },
                    new Object[] {
                        project + "-unrated",
                        project,
                        commit,
                        "Rated fixture",
                        "other-model",
                        1,
                        1000,
                        250,
                    }));
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).session(login()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(4))
                .andExpect(jsonPath("$.data[0].estimatedCost.currency").value("CNY"))
                .andExpect(jsonPath("$.data[0].estimatedCost.amount").value("0.0012"))
                .andExpect(jsonPath("$.data[1].estimatedCost.currency").value("USD"))
                .andExpect(jsonPath("$.data[1].estimatedCost.amount").value("0"))
                .andExpect(jsonPath("$.data[2].estimatedCost").doesNotExist())
                .andExpect(jsonPath("$.data[3].estimatedCost").doesNotExist());
        } finally {
            jdbcTemplate.update("DELETE FROM spk_ai_recipe_calls WHERE project_id = ?",
                project);
        }
    }

    @Test
    void rejectsReachedOrUnverifiableFeeBudgetsBeforeSavingANewCall() {
        String project = "fee-budget-fixture";
        String provider = "Rated fixture";
        String commit = "5".repeat(40);
        UpstreamAnalysisDto analysis = new UpstreamAnalysisDto(commit,
            List.of(),
            List.of(),
            List.of(),
            false,
            List.of(),
            List.of(),
            false,
            List.of(),
            false,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            false,
            0,
            List.of());
        long dayStart = Instant.now()
            .truncatedTo(ChronoUnit.DAYS)
            .toEpochMilli();
        aiProviderService.save(provider,
            new AiProviderSettingsDto("https://models.example",
                "fixture-model",
                1,
                true,
                "synthetic-key",
                null));
        try {
            jdbcTemplate.update("""
                INSERT INTO spk_ai_recipe_calls
                    (id, project_id, commit_sha, provider, model, started_at, elapsed_millis,
                    status, prompt_tokens, completion_tokens)
                VALUES ('fee-fixture', ?, ?, ?, 'fixture-model', ?, 1, 'FAILED', 1000, 250)
                """,
                project,
                commit,
                provider,
                dayStart);
            AiException limit = assertThrows(AiException.class, () ->
                aiProviderService.suggestRecipe(project,
                    provider,
                    analysis,
                    null));
            assertEquals("0050020", limit.getErrorCode());
            jdbcTemplate.update("UPDATE spk_ai_recipe_calls SET status='RUNNING', completion_tokens=NULL WHERE id='fee-fixture'");
            AiException pending = assertThrows(AiException.class, () ->
                aiProviderService.suggestRecipe(project,
                    provider,
                    analysis,
                    null));
            assertEquals("0050021", pending.getErrorCode());

            jdbcTemplate.update("UPDATE spk_ai_recipe_calls SET started_at=? WHERE id='fee-fixture'",
                dayStart - 1);
            aiProviderService.save(provider,
                new AiProviderSettingsDto("https://models.example",
                    "unrated-model",
                    1,
                    true,
                    null,
                    null));
            AiException unrated = assertThrows(AiException.class, () ->
                aiProviderService.suggestRecipe(project,
                    provider,
                    analysis,
                    null));
            assertEquals("0050021", unrated.getErrorCode());
            assertEquals(1,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_ai_recipe_calls WHERE project_id=?",
                    Integer.class,
                    project));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_ai_recipe_calls WHERE project_id=?",
                project);
            aiProviderMapper.deleteById(provider);
        }
    }

    @Test
    @Transactional
    void generatesAValidatedCanvasDraftWithoutSavingOrStartingIt() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/upstream/projects";
        String id = JsonPath.read(mvc
                .perform(authenticatedPost(path, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"AI canvas fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        Object original = ReflectionTestUtils.getField(aiDraftService,
            "providers");
        String valid = """
        {"steps":[{"id":"compile","kind":"SCRIPT","after":[],"script":{
            "image":"sha256:%s","workDirectory":".","command":"echo ok"}},
            {"id":"source","kind":"RESOURCE","value":"DIRECT","after":["compile"],
             "values":{"inputs":[{"name":"url","type":"STRING","literal":"https://example.com/fixture.spk"},
               {"name":"sha256","type":"STRING","literal":"%s"}],"outputs":[]},
             "settings":{"confirmed":true}},
            {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["source"]},
            {"id":"review","kind":"APPROVAL","after":["verify"]},
            {"id":"publish","kind":"PUBLISH","after":["review"],"conditions":{"review":"TRUE"}}],"missing":[]}
        """.formatted("a".repeat(64), "b".repeat(64));
        try {
            ReflectionTestUtils.setField(aiDraftService,
                "providers",
                new AiProviderServiceImpl() {
                    @Override
                    public JsonNode chatDraft(String project,
                        String provider,
                        String model,
                        ObjectNode payload) {
                        assertEquals(id, project);
                        assertTrue(payload
                                .path("messages")
                                .path(0)
                                .path("content")
                                .asText()
                                .contains("SSPKS 流水线配置"));
                        String catalog = payload
                            .path("messages")
                            .path(1)
                            .path("content")
                            .asText();
                        assertTrue(catalog.contains("\"RESOURCE\""));
                        assertFalse(catalog.contains("\"FETCH_SPK\""));
                        ObjectNode choice = objectMapper
                            .createObjectNode()
                            .put("finish_reason", "stop");
                        choice.putObject("message").put("content", valid);
                        return choice;
                    }
                });
            String request = objectMapper
                .createObjectNode()
                .put("projectId", id)
                .put("provider", "fixture")
                .put("prompt", "生成编译节点")
                .toString();
            MvcResult generated = mvc
                .perform(authenticatedPost("/api/admin/ai/drafts/workflow",
                        session,
                        token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configuration.scheduled").value(false))
                .andExpect(jsonPath("$.data.configuration.steps[0].id").value("compile"))
                .andExpect(jsonPath("$.data.configuration.steps[1].kind").value("RESOURCE"))
                .andExpect(jsonPath("$.data.configuration.steps[1].settings.confirmed").isEmpty())
                .andReturn();
            JsonNode configuration = objectMapper
                .readTree(generated.getResponse().getContentAsString())
                .path("data")
                .path("configuration");
            mvc.perform(put(path + "/" + id + "/workflow")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(configuration.toString())).andExpect(status().isBadRequest());
            assertTrue(workflowService.configuration(id).steps().isEmpty());
            assertTrue(workflowService.recent(id).isEmpty());
        } finally {
            ReflectionTestUtils.setField(aiDraftService, "providers", original);
        }
    }

    @Test
    @Transactional
    void savesMultipleAiModelsAndRemovesADeletedProviderFromProjectPolicies() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String name = "Multi-model fixture";
        String path = "/api/admin/ai/providers/{name}";
        mvc.perform(put(path, name)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"baseUrl":"https://models.example/v1","model":"second","models":["first","second"],
                     "timeoutSeconds":10,"enabled":true,"apiKey":"test-provider-secret"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.models[0]").value("first"))
            .andExpect(jsonPath("$.data.model").value("second"))
            .andExpect(jsonPath("$.data.apiKey").doesNotExist());
        jdbcTemplate.update("INSERT INTO spk_ai_recipe_policies VALUES (?, ?, 5, 1024)",
            "delete-provider-fixture",
            "[\"Multi-model fixture\",\"Fallback\"]");
        mvc.perform(delete(path, name)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isOk());
        assertEquals(List.of("Fallback"),
            aiProviderService
                .recipePolicy("delete-provider-fixture")
                .providers());
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_ai_provider_models WHERE provider_name = ?",
                Integer.class,
                name));
    }

    @Test
    void showsAiConfigurationWithoutExposingCredentialReference() throws Exception {
        String path = "/api/admin/ai/providers";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        MockHttpSession session = login();
        Cookie credentialToken = csrfCookie();
        mvc.perform(put(path + "/{name}", "Test Provider")
                .session(session)
                .cookie(credentialToken)
                .header("X-XSRF-TOKEN", credentialToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"baseUrl":"https://models.example","model":"fixture-model","timeoutSeconds":10,"enabled":true}
                    """)).andExpect(status().isOk());
        mvc.perform(get(path).session(login()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].name").value("Test Provider"))
            .andExpect(jsonPath("$.data[0].model").value("fixture-model"))
            .andExpect(jsonPath("$.data[0].credentialConfigured").value(false))
            .andExpect(jsonPath("$.data[0].protocol").value("OPENAI_COMPATIBLE"))
            .andExpect(jsonPath("$.data[0].apiKeyEnv").doesNotExist());
        Cookie token = csrfCookie();
        mvc.perform(post(path + "/{name}/check", "Test Provider")
                .session(login())
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0050003"));
        mvc.perform(put(path + "/{name}", "Test Provider")
                .session(session)
                .cookie(credentialToken)
                .header("X-XSRF-TOKEN", credentialToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"baseUrl":"https://models.example","model":"fixture-model","timeoutSeconds":10,
                     "enabled":true,"apiKey":"fixture-credential"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.credentialConfigured").value(true))
            .andExpect(jsonPath("$.data.apiKey").doesNotExist());
        String encrypted = aiProviderMapper
            .selectById("Test Provider")
            .getEncryptedKey();
        assertNotNull(encrypted);
        assertEquals(false, encrypted.contains("fixture-credential"));
        String edit = """
        {"baseUrl":"https://models.example","model":"updated-model","timeoutSeconds":15,"enabled":false}
        """;
        mvc.perform(put(path + "/{name}", "Test Provider")
                .session(session)
                .cookie(credentialToken)
                .header("X-XSRF-TOKEN", credentialToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(edit.replace("models.example", "other.example")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0050007"));
        mvc.perform(put(path + "/{name}", "Test Provider")
                .session(session)
                .cookie(credentialToken)
                .header("X-XSRF-TOKEN", credentialToken.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(edit))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.model").value("updated-model"))
            .andExpect(jsonPath("$.data.credentialConfigured").value(true));
        assertEquals(encrypted,
            aiProviderMapper.selectById("Test Provider").getEncryptedKey());
        mvc.perform(post(path + "/{name}/check", "Test Provider")
                .session(session)
                .cookie(credentialToken)
                .header("X-XSRF-TOKEN", credentialToken.getValue()))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0050006"));
    }

    @Test
    void persistsAiProtocolAndRequiresAKeyWhenSwitchingProtocols() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String endpoint = "/api/admin/ai/providers/{name}";
        String name = "Z Anthropic Fixture";
        ObjectNode settings = objectMapper
            .createObjectNode()
            .put("baseUrl", "https://models.example/v1")
            .put("model", "fixture-model")
            .put("timeoutSeconds", 10)
            .put("enabled", true)
            .put("apiKey", "synthetic-fixture")
            .put("protocol", "ANTHROPIC_MESSAGES");
        try {
            mvc.perform(put(endpoint, name)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settings.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.protocol").value("ANTHROPIC_MESSAGES"))
                .andExpect(jsonPath("$.data.apiKey").doesNotExist());
            assertEquals("ANTHROPIC_MESSAGES",
                aiProviderMapper.findProvider(name).getProtocol());
            String ciphertext = aiProviderMapper
                .findProvider(name)
                .getEncryptedKey();
            settings.remove("apiKey");
            settings.remove("protocol");
            settings.put("model", "second-model");
            mvc.perform(put(endpoint, name)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settings.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.protocol").value("ANTHROPIC_MESSAGES"));
            assertEquals(ciphertext,
                aiProviderMapper.findProvider(name).getEncryptedKey());
            settings.put("protocol", "OPENAI_COMPATIBLE");
            mvc.perform(put(endpoint, name)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settings.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0050007"));
            assertEquals("ANTHROPIC_MESSAGES",
                aiProviderMapper.findProvider(name).getProtocol());
        } finally {
            aiProviderMapper.deleteById(name);
        }
    }

    @Test
    void rejectsStaleAiProviderUpdatesAfterAnotherSave() {
        AiProviderDo previous = new AiProviderDo();
        previous.setName("Z Concurrency Fixture");
        previous.setBaseUrl("https://models.example");
        previous.setModel("initial");
        previous.setTimeoutSeconds(10);
        previous.setEnabled(true);
        aiProviderMapper.insert(previous);

        AiProviderDo attempted = aiProviderMapper.selectById(previous.getName());
        attempted.setBaseUrl("https://other.example");
        AiProviderDo updated = aiProviderMapper.selectById(previous.getName());
        updated.setEncryptedKey("ciphertext-fixture");
        aiProviderMapper.updateById(updated);

        ServiceException conflict = assertThrows(ServiceException.class, () ->
            ReflectionTestUtils.invokeMethod(aiProviderService,
                "updateProvider",
                previous,
                attempted));
        assertEquals("0050008", conflict.getErrorCode());
        AiProviderDo stored = aiProviderMapper.selectById(previous.getName());
        assertEquals("https://models.example", stored.getBaseUrl());
        assertEquals("ciphertext-fixture", stored.getEncryptedKey());
    }

    @Test
    void changesPersistedAdminPasswordAndEndsCurrentSession() throws Exception {
        String username = "password-fixture";
        String previousPassword = "previous-test-password";
        String newPassword = "replacement-test-password";
        AdminAccountDo account = new AdminAccountDo();
        account.setUsername(username);
        account.setPasswordHash(PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(previousPassword));
        adminAccountMapper.insert(account);
        MockHttpSession session = (MockHttpSession) mvc
            .perform(adminLogin(username, previousPassword))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        assertNotNull(session);
        Cookie token = csrfCookie();
        mvc.perform(post("/api/admin/password")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"currentPassword":"previous-test-password","newPassword":"replacement-test-password"}
                    """)).andExpect(status().isOk());
        assertEquals(true, session.isInvalid());
        mvc.perform(adminLogin(username, previousPassword))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.errorCode").value("0020009"));
        mvc.perform(adminLogin(username, newPassword))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));
    }

    private MockHttpServletRequestBuilder adminLogin(String username,
        String password) throws Exception {
        Cookie token = csrfCookie();
        return post("/api/login")
            .cookie(token)
            .header("X-XSRF-TOKEN", token.getValue())
            .param("username", username)
            .param("password", password);
    }

    @Test
    void previewsExternalDsmCatalogWithoutDownloadingPackages() throws Exception {
        String catalog = """
        {"packages":[{"package":"sample","version":"1.0-1","dname":"Sample","size":42,
         "link":"https://packages.example/sample.spk","md5":"0123456789abcdef0123456789abcdef"}]}
        """;
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/sources/preview";
        mvc.perform(multipart(path)
                .file(new MockMultipartFile("catalog",
                        "index.json",
                        "application/json",
                        catalog.getBytes(StandardCharsets.UTF_8)))
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].packageId").value("sample"))
            .andExpect(jsonPath("$.data[0].version").value("1.0-1"))
            .andExpect(jsonPath("$.data[0].downloadUrl").value("https://packages.example/sample.spk"));
        mvc.perform(multipart(path)
                .file(new MockMultipartFile("catalog",
                        "index.json",
                        "application/json",
                        catalog
                            .replace("https://packages.example/sample.spk",
                                "file:///tmp/sample.spk")
                            .getBytes(StandardCharsets.UTF_8)))
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0060001"));
    }

    @Test
    void pagesCatalogSnapshotsInDatabaseAndKeepsImportOrdinals() throws Exception {
        String catalog = """
        {"packages":[
          {"package":"alpha","version":"1.0-1","dname":"Alpha","link":"https://packages.example/alpha.spk"},
          {"package":"beta","version":"2.0-1","dname":"Beta","link":"https://packages.example/beta.spk"}
        ]}
        """;
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/sources/catalog-pages";
        String id = JsonPath.read(mvc
                .perform(multipart(path + "/upload")
                        .file(new MockMultipartFile("catalog",
                                "index.json",
                                "application/json",
                                catalog.getBytes(StandardCharsets.UTF_8)))
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data");
        try {
            mvc.perform(get(path + "/" + id)
                    .session(session)
                    .param("page", "2")
                    .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].index").value(1));
            mvc.perform(get(path + "/" + id)
                    .session(session)
                    .param("keyword", "BETA")
                    .param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items[0].item.packageId").value("beta"))
                .andExpect(jsonPath("$.data.items[0].index").value(1));
            String raw = JsonPath.read(mvc
                    .perform(get(path + "/" + id + "/file").session(session))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(),
                "$.data");
            assertEquals(catalog,
                new String(Base64.getDecoder().decode(raw),
                    StandardCharsets.UTF_8));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_external_catalog_snapshots WHERE id=?",
                id);
        }
    }

    @Test
    @Transactional
    void pagesProjectSourceAndScheduleRowsWithSqlFilters() throws Exception {
        jdbcTemplate.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES (?,?,?,?,?,?)",
            "pager-git",
            "Pagination Git",
            "https://github.com/example/page-fixture",
            "TAG",
            "v1.0",
            "");
        jdbcTemplate.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES (?,?,?,?,?,?)",
            "pager-independent",
            "Pagination Independent",
            "",
            "WORKSPACE",
            "",
            "");
        jdbcTemplate.update("INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json) VALUES (?,1,?,?)",
            "pager-git",
            "pager-revision",
            "[]");
        jdbcTemplate.update("INSERT INTO upstream_workflow_entries(project_id,id,rule_json,next_at) VALUES (?,?,?,?)",
            "pager-git",
            "pager-cron",
            "{\"mode\":\"CRON\",\"enabled\":true,\"name\":\"nightly fixture\"}",
            100000L);
        jdbcTemplate.update("INSERT INTO spk_external_sources(id,name,url,firmware) VALUES (?,?,?,?)",
            "pager-source",
            "Pagination Source",
            "https://packages.example",
            "7.4-90080");
        jdbcTemplate.update("INSERT INTO spk_external_source_sync(source_id,interval_minutes,next_check) VALUES (?,?,?)",
            "pager-source",
            10,
            100001L);
        MockHttpSession session = login();
        String projects = "/api/admin/upstream/projects";
        mvc.perform(get(projects + "/page")
                .session(session)
                .param("keyword", "Pagination")
                .param("kind", "independent")
                .param("page", "2")
                .param("pageSize", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.page").value(1))
            .andExpect(jsonPath("$.data.items[0].id").value("pager-independent"));
        mvc.perform(get(projects + "/schedules/page")
                .session(session)
                .param("keyword", "nightly fixture")
                .param("projectId", "pager-git")
                .param("status", "已启用"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].entryId").value("pager-cron"));
        mvc.perform(get("/api/admin/sources/configurations/page")
                .session(session)
                .param("keyword", "pagination source")
                .param("status", "已启用"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.items[0].intervalMinutes").value(10));
    }

    @Test
    void importsOnlyExternalPackagesMatchingTheSelectedCatalogEntry() throws Exception {
        byte[] bytes = spk("12.0-1");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        String catalog = """
        {"packages":[{"package":"demo","version":"12.0-1","size":%d,
         "link":"https://packages.example/demo.spk?signature=fixture","md5":"%s"}]}
        """.formatted(bytes.length, digest);
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        MockMultipartFile file = new MockMultipartFile("file",
            "demo.spk",
            "application/octet-stream",
            bytes);
        for (String mismatch : List.of(catalog.replace(digest, "0123456789abcdef0123456789abcdef"),
            catalog.replace("12.0-1", "12.0-2"),
            catalog.replace("\"size\":" + bytes.length,
                "\"size\":" + (bytes.length + 1)))) {
            mvc.perform(multipart("/api/admin/sources/import")
                    .file(file)
                    .file(new MockMultipartFile("catalog",
                            mismatch.getBytes(StandardCharsets.UTF_8)))
                    .param("index", "0")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0060003"));
        }
        MockHttpServletRequestBuilder upload = multipart("/api/admin/sources/import")
            .file(file)
            .file(new MockMultipartFile("catalog",
                    catalog.getBytes(StandardCharsets.UTF_8)))
            .param("index", "0")
            .session(session)
            .cookie(token)
            .header("X-XSRF-TOKEN", token.getValue());
        MvcResult imported = mvc
            .perform(upload)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value("12.0-1"))
            .andExpect(jsonPath("$.data.state").value("DRAFT"))
            .andReturn();
        JsonNode artifact = objectMapper
            .readTree(imported.getResponse().getContentAsString())
            .path("data");
        mvc.perform(upload).andExpect(jsonPath("$.data.id").value(artifact.path("id").asText()));
        assertArtifactListMetadata(session,
            artifact.path("id").asText(),
            "EXTERNAL");
        String sourcesPath =
            "/api/admin/sources/artifacts/" + artifact.path("id").asText();
        mvc.perform(get(sourcesPath)).andExpect(status().isUnauthorized());
        mvc.perform(get(sourcesPath).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].sourceUrl").value("https://packages.example/demo.spk"))
            .andExpect(jsonPath("$.data[0].md5").value(digest))
            .andExpect(jsonPath("$.data[0].sha256").value(artifact.path("sha256").asText()));
    }

    @Test
    void importsRemotePackageAfterRedistributionConfirmation() throws Exception {
        byte[] contents = spk("13.0-1");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(contents));
        byte[] manifest = """
        {"packages":[{"package":"demo","version":"13.0-1","size":%d,
         "link":"https://assets.example/demo.spk","md5":"%s"}]}
        """
            .formatted(contents.length, digest)
            .getBytes(StandardCharsets.UTF_8);
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/sources/import-remote";
        MockMultipartFile catalog = new MockMultipartFile("catalog", manifest);
        mvc.perform(multipart(path)
                .file(catalog)
                .param("index", "0")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0060007"));
        mvc.perform(multipart(path)
                .file(catalog)
                .param("index", "0")
                .param("redistributionConfirmed", "true")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0060004"));

        Object original = ReflectionTestUtils.getField(externalImportService,
            "externalCatalogClient");
        ReflectionTestUtils.setField(externalImportService,
            "externalCatalogClient",
            new ExternalCatalogClient() {
                @Override
                public void download(URI uri,
                    Path target,
                    Long expectedSize,
                    String bearer) {
                    assertNull(bearer);
                    assertEquals("https://assets.example/demo.spk",
                        uri.toString());
                    assertEquals(contents.length, expectedSize.longValue());
                    try {
                        Files.write(target, contents);
                    } catch (IOException exception) {
                        throw new UncheckedIOException(exception);
                    }
                }
            });
        try {
            mvc.perform(multipart(path)
                    .file(catalog)
                    .param("index", "0")
                    .param("redistributionConfirmed", "true")
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("13.0-1"))
                .andExpect(jsonPath("$.data.state").value("DRAFT"));
        } finally {
            ReflectionTestUtils.setField(externalImportService,
                "externalCatalogClient",
                original);
        }
    }

    @Test
    void importsPrivateSameOriginPackageAfterRecheckingCatalog() throws Exception {
        byte[] contents = spk("13.0-2");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(contents));
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String path = "/api/admin/sources/configurations";
        MvcResult saved = mvc
            .perform(authenticatedPost(path, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Z private suite","url":"https://saved-catalog.example/private",
                        "firmware":"7.4-90080","token":"fixture-private-token"}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        String endpoint = path + "/" + id + "/import-authenticated";
        String selection = """
        {"index":0,"packageId":"demo","version":"13.0-2","md5":"%s"}
        """.formatted(digest);
        String[] assetHost = { "assets.example" };
        int[] downloads = { 0 };
        URI[] lastQuery = { null };
        String[] expectedBearer = { "fixture-private-token" };
        ExternalCatalogClient fakeOrigin = new ExternalCatalogClient() {
            @Override
            public byte[] fetch(URI uri, String bearer) {
                lastQuery[0] = uri;
                assertEquals("saved-catalog.example", uri.getHost());
                assertEquals("fixture-private-token", bearer);
                return """
                {"packages":[{"package":"demo","version":"13.0-2","size":%d,
                "link":"https://%s/demo.spk","md5":"%s"}]}
                """
                    .formatted(contents.length, assetHost[0], digest)
                    .getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void download(URI uri,
                Path target,
                Long expectedSize,
                String bearer) {
                downloads[0]++;
                assertEquals("https://saved-catalog.example/demo.spk",
                    uri.toString());
                assertEquals(expectedBearer[0], bearer);
                assertEquals(contents.length, expectedSize.longValue());
                try {
                    Files.write(target, contents);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }
        };
        Object oldCatalogClient = ReflectionTestUtils.getField(externalCatalogService,
            "externalCatalogClient");
        Object oldImportClient = ReflectionTestUtils.getField(externalImportService,
            "externalCatalogClient");
        ReflectionTestUtils.setField(externalCatalogService,
            "externalCatalogClient",
            fakeOrigin);
        ReflectionTestUtils.setField(externalImportService,
            "externalCatalogClient",
            fakeOrigin);
        try {
            mvc.perform(authenticatedPost(endpoint, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(selection))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0060007"));
            mvc.perform(authenticatedPost(endpoint, session, csrf)
                    .param("redistributionConfirmed", "true")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(selection))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0060015"));
            assetHost[0] = "saved-catalog.example";
            mvc.perform(authenticatedPost(endpoint, session, csrf)
                    .param("redistributionConfirmed", "true")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(selection.replace("13.0-2", "13.0-1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0060014"));
            assertEquals(0, downloads[0]);
            mvc.perform(authenticatedPost(endpoint, session, csrf)
                    .param("redistributionConfirmed", "true")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(selection))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("13.0-2"))
                .andExpect(jsonPath("$.data.state").value("DRAFT"));
            assertEquals(1, downloads[0]);

            String matrixEndpoint = path + "/" + id + "/matrix/import";
            String matrixSelection = """
            {"target":{"unique":"synology_geminilake_920+","arch":"geminilake","firmware":"7.2-72806"},
            "packageId":"demo","version":"13.0-2","md5":"%s","size":%d,
            "redistributionConfirmed":true,"useDownloadToken":false}
            """.formatted(digest, contents.length);
            mvc.perform(authenticatedPost(matrixEndpoint, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(matrixSelection.replace(digest, "bb".repeat(16))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0060014"));
            assertEquals(1, downloads[0]);
            expectedBearer[0] = null;
            mvc.perform(authenticatedPost(matrixEndpoint, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(matrixSelection))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("13.0-2"))
                .andExpect(jsonPath("$.data.state").value("DRAFT"));
            assertTrue(lastQuery[0].getRawQuery().contains("build=72806"));
            assertEquals(2, downloads[0]);
        } finally {
            ReflectionTestUtils.setField(externalCatalogService,
                "externalCatalogClient",
                oldCatalogClient);
            ReflectionTestUtils.setField(externalImportService,
                "externalCatalogClient",
                oldImportClient);
        }
    }

    private void checkSavedCandidate(String path,
        MockHttpSession session) throws Exception {
        String api = "https://api.github.com/repos/SampleOwner/library-demo";
        String sha = "0123456789abcdef0123456789abcdef01234567";
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(api + "/git/ref/tags/v2.0.0"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        sha +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withTooManyRequests().header("Retry-After", "0"));
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(api + "/git/ref/tags/v2.0.0"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        sha +
                        "\"}}",
                    MediaType.APPLICATION_JSON));

        String movedTagSha = "f".repeat(40);
        for (int check = 0; check < 2; check++) {
            upstream
                .expect(requestTo(api + "/releases/latest"))
                .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                        MediaType.APPLICATION_JSON));
            upstream.expect(requestTo(api + "/git/ref/tags/v2.0.0")).andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted(movedTagSha),
                    MediaType.APPLICATION_JSON));
        }
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(api + "/git/ref/tags/v2.0.0")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(sha),
                MediaType.APPLICATION_JSON));

        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(api))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(api + "/git/ref/tags/v1"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(api + "/git/ref/heads/codex%2Flibrary-demo-custom"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(api + "/git/ref/tags/v2.0.0")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(sha),
                MediaType.APPLICATION_JSON));

        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v1.9.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(api + "/git/ref/tags/v1.9.0")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(movedTagSha),
                MediaType.APPLICATION_JSON));

        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"v2.0.0\"}",
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(api + "/git/ref/tags/v2.0.0")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(sha),
                MediaType.APPLICATION_JSON));

        Cookie token = csrfCookie();
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            mvc.perform(post(path)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isUnauthorized());
            mvc.perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("source", "BRANCH"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("RELEASE"))
                .andExpect(jsonPath("$.data.commitSha").value(sha))
                .andExpect(jsonPath("$.data.change").value("FIRST_SEEN"));
            mvc.perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.errorCode").value("0030003"));
            mvc.perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("UNCHANGED"));
            String projectId = path.split("/")[5];
            jdbcTemplate.update("""
                INSERT OR REPLACE INTO spk_build_automation
                    (project_id, pipeline_revision_id, version_base, next_revision, enabled)
                VALUES (?, 'fixture-revision', '1.0', 1, TRUE)
                """,
                projectId);
            buildAutomationService.queue(projectId,
                new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH", "main", sha),
                    "UNCHANGED",
                    null));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_automation_runs WHERE project_id = ?",
                    Integer.class,
                    projectId));
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("COMMIT_CHANGED"))
                .andExpect(jsonPath("$.data.commitSha").value(movedTagSha));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("UNCHANGED"));
            mvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commitSha").value(movedTagSha))
                .andExpect(jsonPath("$.data.checkedAt").isNotEmpty());
            String events = "/api/admin/platform/events";
            mvc.perform(get(events)).andExpect(status().isUnauthorized());
            MvcResult history = mvc
                .perform(get(events).session(session).param("category", "UPSTREAM"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.outcome == 'FIRST_SEEN')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.outcome == 'AUTO_BUILD_PAUSED')].outcome").value(contains("AUTO_BUILD_PAUSED")))
                .andExpect(jsonPath("$.data[?(@.outcome == 'COMMIT_CHANGED')].outcome").value(contains("COMMIT_CHANGED")))
                .andExpect(jsonPath("$.data[?(@.errorCode == '0030003')]").isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.category != 'UPSTREAM')]").isEmpty())
                .andExpect(jsonPath("$.data[0].occurredAt").isNumber())
                .andExpect(jsonPath("$.data[0].read").value(false))
                .andReturn();
            String eventId = JsonPath.read(history.getResponse().getContentAsString(),
                "$.data[0].id");
            String payload = """
            {"events":[{"id":"%s","category":"UPSTREAM"}]}
            """.formatted(eventId);
            mvc.perform(authenticatedPost(events + "/read", session, token)
                    .param("category", "UPSTREAM")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload)).andExpect(status().isOk());
            mvc.perform(get(events).session(session).param("category", "UPSTREAM"))
                .andExpect(jsonPath("$.data[0].read").value(true))
                .andExpect(jsonPath("$.data[1].read").value(false));
            assertTrue(platformEvents
                    .recent("UPSTREAM", "other-admin")
                    .stream()
                    .noneMatch(event -> event.read()));
            String failuresPath = path.replaceFirst("/candidate$", "/failures");
            mvc.perform(get(failuresPath)).andExpect(status().isUnauthorized());
            mvc.perform(get(failuresPath).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].errorCode").value("0030003"))
                .andExpect(jsonPath("$.data[0].occurredAt").isNotEmpty());
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("COMMIT_CHANGED"))
                .andExpect(jsonPath("$.data.commitSha").value(sha));
            jdbcTemplate.update("UPDATE spk_build_automation SET enabled = TRUE WHERE project_id = ?",
                projectId);
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("NO_CANDIDATE"));
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("FIRST_SEEN"))
                .andExpect(jsonPath("$.data.commitSha").value(sha));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_automation_runs WHERE project_id = ?",
                    Integer.class,
                    projectId));
            jdbcTemplate.update("UPDATE spk_build_automation SET enabled = TRUE WHERE project_id = ?",
                projectId);
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ref").value("v1.9.0"))
                .andExpect(jsonPath("$.data.change").value("VERSION_DECREASED"));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_automation_runs WHERE project_id = ?",
                    Integer.class,
                    projectId));
            mvc.perform(get(events).session(session).param("category", "UPSTREAM")).andExpect(jsonPath("$.data[?(@.outcome == 'VERSION_DECREASED')]").isNotEmpty());
            mvc.perform(authenticatedPost(path, session, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.change").value("REFERENCE_CHANGED"))
                .andExpect(jsonPath("$.data.commitSha").value(sha));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
        }
    }

    @Test
    @Transactional
    void restoresSavedAnalysisAndRetainsItAfterAFailedRefresh() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String repository = "https://github.com/example/analysis";
        String commit = "a".repeat(40);
        String next = "b".repeat(40);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer refs = MockRestServiceServer.bindTo(builder).build();
        refs.expect(requestTo("https://api.github.com/repos/example/analysis/git/ref/heads/main")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(commit),
                MediaType.APPLICATION_JSON));
        refs.expect(requestTo("https://api.github.com/repos/example/analysis/git/ref/heads/main")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(next),
                MediaType.APPLICATION_JSON));
        refs.expect(requestTo("https://api.github.com/repos/example/analysis/compare/" +
                    commit +
                    "..." +
                    next +
                    "?per_page=1")).andRespond(withSuccess("{\"status\":\"ahead\"}", MediaType.APPLICATION_JSON));
        Object client = ReflectionTestUtils.getField(github, "client");
        Object git = ReflectionTestUtils.getField(upstreamAnalysis, "git");
        boolean[] fail = { false };
        ReflectionTestUtils.setField(github, "client", builder.build());
        ReflectionTestUtils.setField(upstreamAnalysis,
            "git",
            new HttpsGitVersionLookup() {
                @Override
                public BuildFiles buildFiles(String url,
                    String sha,
                    GitRepositoryAccessDto access) {
                    assertEquals(repository, url);
                    assertEquals(commit, sha);
                    if (fail[0]) {
                        throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED,
                            new IOException("diagnostic that should stay private"));
                    }
                    return new BuildFiles(List.of("pom.xml"),
                        Map.of("pom.xml", "<project/>"),
                        List.of("frontend/package.json",
                            "frontend/package-lock.json"),
                        false);
                }
            });
        try {
            MvcResult project = mvc
                .perform(authenticatedPost(projects, session, csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Stored analysis","repository":"https://github.com/example/analysis",
                            "source":"BRANCH","refName":"main","fallbackBranch":""}
                            """))
                .andExpect(status().isOk())
                .andReturn();
            String id = JsonPath.read(project.getResponse().getContentAsString(),
                "$.data.id");
            String route = projects + "/" + id;
            mvc.perform(authenticatedPost(route + "/candidate", session, csrf)).andExpect(status().isOk());
            String report = route + "/analysis";
            mvc.perform(get(report).session(session).param("commitSha", commit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(authenticatedPost(report, session, csrf).param("commitSha",
                    commit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildLocations[1].workDirectory").value("frontend"));
            mvc.perform(get(report).param("commitSha", commit)).andExpect(status().isUnauthorized());
            mvc.perform(get(report).session(session).param("commitSha", commit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.analysis.commitSha").value(commit))
                .andExpect(jsonPath("$.data.analyzedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.errorCode").isEmpty());
            fail[0] = true;
            mvc.perform(authenticatedPost(report, session, csrf).param("commitSha",
                    commit))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.errorCode").value("0030022"));
            MvcResult attempted = mvc
                .perform(get(report).session(session).param("commitSha", commit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.analysis.buildLocations[1].templates[0]").value("npm"))
                .andExpect(jsonPath("$.data.errorCode").value("0030022"))
                .andExpect(jsonPath("$.data.attemptedAt").isNumber())
                .andReturn();
            assertFalse(attempted
                    .getResponse()
                    .getContentAsString()
                    .contains("diagnostic that should stay private"));
            mvc.perform(authenticatedPost(route + "/candidate", session, csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commitSha").value(next));
            mvc.perform(get(report).session(session).param("commitSha", next))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(get(report).session(session).param("commitSha", commit)).andExpect(status().isConflict());
            refs.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            ReflectionTestUtils.setField(upstreamAnalysis, "git", git);
        }
    }

    @Test
    @Transactional
    void preparesTheNpmLockFromTheDetectedCommitAndPublishesAnArchiveOutput() throws Exception {
        Path cache = Files.createDirectory(directory.resolve("workspace-npm-archives"));
        String projectPath = "/api/admin/upstream/projects";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String repository = "https://github.com/example/lock-project";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projectPath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Locked dependency fixture","source":"RELEASE","repository":"%s"}
                            """.formatted(repository)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(put(projectPath + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"scheduled":true,"steps":[{"id":"source","kind":"DETECT","after":[]},
                     {"id":"selection","kind":"READ_SOURCE_VALUE","after":["source"],"values":{"inputs":[
                      {"name":"repository","type":"STRING","binding":{"stepId":"source","output":"repository"}},
                      {"name":"commit","type":"STRING","binding":{"stepId":"source","output":"commit"}},
                      {"name":"path","type":"STRING","literal":"version.py"},
                      {"name":"format","type":"STRING","literal":"ASSIGNMENT"},
                      {"name":"selector","type":"STRING","literal":"DEPENDENCY_LOCK"}
                     ]}},
                     {"id":"cache","kind":"PREPARE_NPM","after":["source","selection"],"values":{"inputs":[
                      {"name":"repository","type":"STRING","binding":{"stepId":"source","output":"repository"}},
                      {"name":"commit","type":"STRING","binding":{"stepId":"source","output":"commit"}},
                      {"name":"path","type":"STRING","binding":{"stepId":"selection","output":"text"}}
                     ]}}]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[2].outputPorts[0].type").value("ARCHIVE"));

        String commit = "c".repeat(40);
        String address =
            "https://registry.npmjs.org/fixture/-/fixture-1.0.0.tgz";
        byte[] data = "npm fixture dependency".getBytes(StandardCharsets.UTF_8);
        String integrity = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(data));
        byte[] lock = """
        {"lockfileVersion":3,"packages":{"":{},"node_modules/fixture":{
          "resolved":"%s","integrity":"sha512-%s"
        }}}
        """
            .formatted(address, integrity)
            .getBytes(StandardCharsets.UTF_8);
        Object resourceSteps = ReflectionTestUtils.getField(workflowService,
            "flowResources");
        Object savedGit = ReflectionTestUtils.getField(resourceSteps, "git");
        Object locked = ReflectionTestUtils.getField(resourceSteps,
            "lockedDependencies");
        assertNotNull(locked);
        Object archives = ReflectionTestUtils.getField(locked, "archives");
        assertNotNull(archives);
        Object savedDirectory = ReflectionTestUtils.getField(archives,
            "directory");
        Object savedMirror = ReflectionTestUtils.getField(locked, "mirrors");
        ReflectionTestUtils.setField(archives, "directory", cache.toString());
        ReflectionTestUtils.setField(resourceSteps,
            "git",
            new HttpsGitVersionLookup() {
                @Override
                public byte[] sourceFile(String repo,
                    String revision,
                    String path,
                    GitRepositoryAccessDto credentials) {
                    assertEquals(repository, repo);
                    assertEquals(commit, revision);
                    assertNull(credentials);
                    if ("version.py".equals(path)) {
                        return """
                        DEPENDENCY_LOCK = "web/package-lock.json" # Build source
                        """.getBytes(StandardCharsets.UTF_8);
                    }
                    assertEquals("web/package-lock.json", path);
                    return lock;
                }
            });
        ReflectionTestUtils.setField(locked,
            "mirrors",
            new BuildDependencyMirrorClient() {
                @Override
                public <T> T readRegistry(String url,
                    BiFunction<InputStream, Long, T> read) {
                    assertEquals(address, url);
                    return read.apply(new ByteArrayInputStream(data),
                        (long) data.length);
                }
            });
        try {
            assertTrue(workflowService.enqueueScheduled(project,
                    new UpstreamCheckDto(new UpstreamCandidateDto("RELEASE", "v1.0.0", commit),
                        "FIRST",
                        Instant.now().toString(),
                        repository,
                        null)));
            workflowService.executeNext();
            workflowService.executeNext();
            String id = workflowService.recent(project).getFirst().id();
            UpstreamWorkflowDto.Run finished = workflowService.readRun(project,
                id);
            assertEquals("SUCCEEDED", finished.state());
            assertEquals("web/package-lock.json",
                finished.nodes().get(1).outputs().get("text").asText());
            JsonNode archive = finished.nodes().get(2).outputs().get("archive");
            assertTrue(Files.isRegularFile(cache.resolve(archive.path("sha256").asText() + ".tar.gz")));
        } finally {
            ReflectionTestUtils.setField(resourceSteps, "git", savedGit);
            ReflectionTestUtils.setField(locked, "mirrors", savedMirror);
            ReflectionTestUtils.setField(archives, "directory", savedDirectory);
        }
    }

    @Test
    @Transactional
    void bindsVerifiedArchivesToTheSameRecipeAcrossReleaseVersions() throws Exception {
        Path archiveDirectory = Files.createDirectory(directory.resolve("workflow-test-archives"));
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projectsPath = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projectsPath, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Typed ports fixture","repository":"https://github.com/example/ports",
                             "source":"RELEASE","refName":"","fallbackBranch":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String workflow = projectsPath + "/" + project + "/workflow";
        String recipes = "/api/admin/builds/projects/" + project + "/pipelines";
        ObjectNode recipeDraft = objectMapper
            .createObjectNode()
            .put("packageStep", "bundle")
            .put("packageInfo",
                """
                package="ports-fixture"
                version="1.0.0"
                arch="geminilake"
                os_min_ver="7.0-40000"
                description="Workflow ports fixture"
                """)
            .put("serviceScript", "#!/bin/sh\nexit 0");
        recipeDraft
            .putArray("stages")
            .addObject()
            .put("name", "Bundle")
            .put("stepKey", "bundle")
            .put("executor", "shell")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("command",
                "test -s /dependency-cache/app.zip && mkdir dist && cp /dependency-cache/app.zip dist/")
            .put("dependencyInput", "frontend");
        String recipe = JsonPath.read(mvc
                .perform(authenticatedPost(recipes, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(recipeDraft.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.schemaVersion").value(8))
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(recipes + "/" + recipe + "/approve",
                session,
                token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stages[0].dependencyInput").value("frontend"));

        String graph = """
        {"steps":[
          {"id":"source","kind":"DETECT","after":[]},
          {"id":"frontend-release","kind":"RESOLVE_RELEASE","after":["source"],
           "values":{"inputs":[
             {"name":"repository","type":"STRING","literal":"https://github.com/example/frontend"},
             {"name":"tag","type":"STRING","binding":{"stepId":"source","output":"ref"}}]}},
          {"id":"download","kind":"RELEASE_ARCHIVE","after":["frontend-release"],
           "values":{"inputs":[
             {"name":"release","type":"RELEASE","binding":{"stepId":"frontend-release","output":"release"}},
             {"name":"name","type":"STRING","literal":"app.zip"}]}},
          {"id":"prepare-source","kind":"PREPARE_SOURCE","after":["source"],
           "values":{"inputs":[
             {"name":"repository","type":"STRING","binding":{"stepId":"source","output":"repository"}},
             {"name":"commit","type":"STRING","binding":{"stepId":"source","output":"commit"}}]}},
          {"id":"build","kind":"BUILD_SPK","after":["source","download","prepare-source"],"value":"%s","versionFromTag":true,
           "values":{"inputs":[
             {"name":"frontend","type":"ARCHIVE","binding":{"stepId":"download","output":"archive"}},
             {"name":"sourceArchive","type":"SOURCE_ARCHIVE","binding":{"stepId":"prepare-source","output":"archive"}}]}}
        ]}
        """.formatted(recipe);
        for (String invalid : List.of(graph.replace("\"frontend\",\"type\":\"ARCHIVE\"",
                "\"other\",\"type\":\"ARCHIVE\""),
            graph.replace("\"stepId\":\"download\",\"output\":\"archive\"",
                "\"stepId\":\"source\",\"output\":\"ref\""),
            graph.replace("\"stepId\":\"prepare-source\",\"output\":\"archive\"",
                "\"stepId\":\"download\",\"output\":\"archive\""))) {
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(put(workflow)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(graph))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[2].outputPorts[0].type").value("ARCHIVE"));
        mvc.perform(get("/api/admin/upstream/workflow-node-ports").session(session)).andExpect(status().isOk());

        RestClient.Builder rest = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer githubApi = MockRestServiceServer.bindTo(rest).build();
        Map<String, byte[]> attachments = Map.of("v1.0.0",
            "frontend one".getBytes(StandardCharsets.UTF_8),
            "v1.1.0",
            "frontend two".getBytes(StandardCharsets.UTF_8));
        List<String> versions = List.of("v1.0.0", "v1.1.0");
        for (String tag : versions) {
            byte[] asset = attachments.get(tag);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(asset));
            githubApi
                .expect(requestTo("https://api.github.com/repos/example/ports/releases/latest"))
                .andRespond(withSuccess("""
                        {"tag_name":"%s","assets":[]}
                        """.formatted(tag),
                        MediaType.APPLICATION_JSON));
            githubApi
                .expect(requestTo("https://api.github.com/repos/example/ports/git/ref/tags/" +
                            tag))
                .andRespond(withSuccess(commitResponse("a"), MediaType.APPLICATION_JSON));
            githubApi
                .expect(requestTo("https://api.github.com/repos/example/frontend/releases/tags/" +
                            tag))
                .andRespond(withSuccess("""
                        {"tag_name":"%s","assets":[{"name":"app.zip","size":%d,"digest":"sha256:%s",
                          "browser_download_url":"https://github.com/example/frontend/releases/download/%s/app.zip"}]}
                        """.formatted(tag, asset.length, digest, tag),
                        MediaType.APPLICATION_JSON));
            githubApi
                .expect(requestTo("https://api.github.com/repos/example/frontend/git/ref/tags/" +
                            tag))
                .andRespond(withSuccess(commitResponse("b"), MediaType.APPLICATION_JSON));
            githubApi
                .expect(requestTo("https://api.github.com/repos/example/ports/git/commits/" +
                            "a".repeat(40)))
                .andRespond(withSuccess("""
                        {"sha":"%s","tree":{"sha":"%s"},"committer":{"date":"2026-12-07T00:00:00Z"}}
                        """.formatted("a".repeat(40), "c".repeat(40)),
                        MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        Object downloader = ReflectionTestUtils.getField(assetImports,
            "downloader");
        Object dependencyArchives = ReflectionTestUtils.getField(assetImports,
            "dependencyArchives");
        assertNotNull(dependencyArchives);
        Object savedDirectory = ReflectionTestUtils.getField(dependencyArchives,
            "directory");
        List<String> resolved = new ArrayList<>();
        ReflectionTestUtils.setField(github, "client", rest.build());
        ReflectionTestUtils.setField(dependencyArchives,
            "directory",
            archiveDirectory.toString());
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    String tag = URI.create(asset.downloadUrl())
                        .getPath()
                        .split("/")[5];
                    Files.write(target, attachments.get(tag));
                }

                @Override
                public void downloadSource(String owner,
                    String repository,
                    String commit,
                    Path target,
                    long limit) throws IOException {
                    assertEquals("example", owner);
                    assertEquals("ports", repository);
                    assertEquals("a".repeat(40), commit);
                    Files.writeString(target, "fixed source archive fixture");
                }
            });
        try {
            for (String tag : versions) {
                UpstreamWorkflowDto.Run run = workflowService.start(project);
                assertEquals(tag, run.ref());
                workflowService.executeNext();
                workflowService.executeNext();
                workflowService.executeNext();
                workflowService.executeNext();
                prioritizeMatrixJobs(project);
                BuildTaskDo legacy = buildTasks.selectClaimable(true,
                    true,
                    10,
                    true,
                    true,
                    true,
                    true,
                    true,
                    true,
                    "linux/amd64");
                assertTrue(legacy == null || !project.equals(legacy.getProjectId()));
                BuildClaimDto claim = buildTaskService.claim(true,
                    true,
                    11,
                    true,
                    true,
                    true,
                    true,
                    WorkerLease.LOCAL_ACCOUNT);
                assertNotNull(claim);
                assertEquals(recipe, claim.pipeline().id());
                assertEquals(matrixNode(project, "prepare-source")
                        .outputs()
                        .get("archive")
                        .path("sha256")
                        .asText(),
                    claim.sourceArchive());
                try (TarArchiveInputStream source = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archiveDirectory.resolve(claim.sourceArchive() + ".tar.gz"))))) {
                    assertEquals("source.tar.gz",
                        source.getNextEntry().getName());
                    assertEquals("fixed source archive fixture",
                        new String(source.readAllBytes(),
                            StandardCharsets.UTF_8));
                    assertEquals("source.json",
                        source.getNextEntry().getName());
                    assertEquals("c".repeat(40),
                        objectMapper
                            .readTree(source.readAllBytes())
                            .path("tree")
                            .asText());
                }
                String digest = claim
                    .pipeline()
                    .stages()
                    .getFirst()
                    .dependencyArchiveSha256();
                resolved.add(digest);
                assertNull(claim.pipeline().stages().getFirst().dependencyInput());
                assertEquals(digest,
                    matrixNode(project, "download")
                        .outputs()
                        .get("archive")
                        .path("sha256")
                        .asText());
                try (TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archiveDirectory.resolve(digest + ".tar.gz"))))) {
                    assertEquals("app.zip", tar.getNextEntry().getName());
                    assertEquals(new String(attachments.get(tag),
                            StandardCharsets.UTF_8),
                        new String(tar.readAllBytes(), StandardCharsets.UTF_8));
                }
                String info = claim
                    .pipeline()
                    .packageInfo()
                    .replace("version=\"1.0.0\"",
                        "version=\"" + claim.packageVersion() + "\"");
                BuildTaskDto completed = buildTaskService.finish(claim.task().id(),
                    claim.leaseId(),
                    null,
                    null,
                    List.of("claimed:0",
                        "fetch-source:1",
                        "custom-stage-1:2",
                        "assemble-spk:3",
                        "validate-spk:4",
                        "upload-spk:5"),
                    null,
                    null,
                    null,
                    null,
                    new MockMultipartFile("file",
                        "ports-fixture.spk",
                        "application/octet-stream",
                        spkWithInfo(info)));
                assertEquals("SUCCEEDED", completed.state());
                assertEquals("DRAFT",
                    packageStore.find(completed.artifactId(), false).getState());
                wakeWorkflow(run.id(), "build");
                workflowService.executeNext();
                assertEquals("SUCCEEDED", matrixNode(project, "build").state());
                assertEquals(completed.artifactId(),
                    matrixNode(project, "build")
                        .outputs()
                        .get("artifactId")
                        .asText());
            }
            assertNotEquals(resolved.getFirst(), resolved.getLast());
            githubApi.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            ReflectionTestUtils.setField(assetImports,
                "downloader",
                downloader);
            ReflectionTestUtils.setField(dependencyArchives,
                "directory",
                savedDirectory);
        }
    }

    private static String commitResponse(String hexDigit) {
        return ("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
            hexDigit.repeat(40) +
            "\"}}");
    }

    @Test
    void preparesVerifiedReleaseAssetForAnOfflineBuild() throws Exception {
        Path archives = Files.createDirectory(directory.resolve("dependency-archives"));
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult saved = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Release asset fixture","repository":"https://github.com/example/source",
                        "source":"RELEASE","refName":"","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(saved.getResponse().getContentAsString(),
            "$.data.id");
        String route = projects + "/" + id + "/release-dependency";
        String name = "fixture-linux-amd64-" + "a".repeat(100);
        byte[] bytes = "precompiled release binary".getBytes(StandardCharsets.UTF_8);
        String digest =
            "sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String commit = "a".repeat(40);
        String assetUrl =
            "https://github.com/example/source/releases/download/v1.0.0/" +
            name;
        String release = """
        {"tag_name":"v1.0.0","assets":[{"name":"%s","size":%d,"digest":"%s",
        "browser_download_url":"%s"}]}
        """.formatted(name, bytes.length, digest, assetUrl);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder)
            .ignoreExpectOrder(true)
            .build();
        upstream
            .expect(ExpectedCount.times(5),
                requestTo("https://api.github.com/repos/example/source/releases/latest"))
            .andRespond(withSuccess(release, MediaType.APPLICATION_JSON));
        upstream
            .expect(ExpectedCount.times(5),
                requestTo("https://api.github.com/repos/example/source/git/ref/tags/v1.0.0"))
            .andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted(commit),
                    MediaType.APPLICATION_JSON));
        Object originalClient = ReflectionTestUtils.getField(github, "client");
        Object originalDownloader = ReflectionTestUtils.getField(assetImports,
            "downloader");
        int[] downloads = { 0 };
        ReflectionTestUtils.setField(github, "client", builder.build());
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    assertEquals(assetUrl, asset.downloadUrl());
                    byte[] content = bytes.clone();
                    if (++downloads[0] == 1) content[0] ^= 1;
                    Files.write(target, content);
                }
            });
        try {
            String request = """
            {"commitSha":"%s","name":"%s","digest":"%s","releaseTag":"v1.0.0"}
            """.formatted(commit, name, digest);
            mvc.perform(post(route)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request)).andExpect(status().isForbidden());
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request.replace(commit, "b".repeat(40)))).andExpect(status().isConflict());
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request.replace("v1.0.0", "v1.0.1"))).andExpect(status().isConflict());
            assertEquals(0, downloads[0]);
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.errorCode").value("0030010"));
            try (Stream<Path> files = Files.list(archives)) {
                assertEquals(0, files.count());
            }
            MvcResult valid = mvc
                .perform(authenticatedPost(route, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andReturn();
            String archiveSha = JsonPath.read(valid.getResponse().getContentAsString(),
                "$.data.sha256");
            Path archive = archives.resolve(archiveSha + ".tar.gz");
            try (TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archive)))) {
                assertEquals(name, tar.getNextEntry().getName());
                assertEquals(new String(bytes, StandardCharsets.UTF_8),
                    new String(tar.readAllBytes(), StandardCharsets.UTF_8));
                assertEquals(".spk-release.json", tar.getNextEntry().getName());
                JsonNode evidence = objectMapper.readTree(new String(tar.readAllBytes(), StandardCharsets.UTF_8));
                assertEquals(digest, evidence.path("digest").asText());
                assertEquals(commit, evidence.path("commitSha").asText());
                assertEquals("v1.0.0", evidence.path("tag").asText());
            }
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sha256").value(archiveSha));
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", originalClient);
            ReflectionTestUtils.setField(assetImports,
                "downloader",
                originalDownloader);
            try (Stream<Path> files = Files.list(archives)) {
                for (Path file : files.toList()) Files.delete(file);
            }
            Files.delete(archives);
        }
    }

    @Test
    @Transactional
    void resourceRetriesInterruptedReleaseTransferBeforeFailing() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Interrupted release resource","source":"RELEASE",
                             "repository":"https://github.com/example/retry"}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(put(projects + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"scheduled":true,"steps":[
                      {"id":"source","kind":"RESOURCE","value":"PROJECT_RELEASE","after":[],
                        "values":{"inputs":[{"name":"suffix","type":"STRING","literal":".spk"}],"outputs":[]}},
                      {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["source"]}]}
                    """)).andExpect(status().isOk());
        UpstreamCheckDto check = new UpstreamCheckDto(new UpstreamCandidateDto("RELEASE",
                "v1.0",
                "a".repeat(40),
                List.of(new UpstreamAssetDto("fixture.spk",
                        1,
                        "sha256:" + "b".repeat(64),
                        "https://github.com/example/retry/releases/download/v1.0/fixture.spk"))),
            "FIRST",
            Instant.now().toString());
        Object original = ReflectionTestUtils.getField(assetImports,
            "downloader");
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    throw new EOFException("Interrupted release transfer");
                }
            });
        try {
            assertTrue(workflowService.enqueueScheduled(project, check));
            String run = workflowService.recent(project).getFirst().id();
            for (int attempt = 1; attempt <= 3; attempt++) {
                workflowService.executeNext();
                UpstreamWorkflowDto.NodeRun source = matrixNode(project,
                    "source");
                assertEquals(attempt, source.attempts());
                assertEquals(attempt < 3 ? "PENDING" : "FAILED",
                    source.state());
                if (attempt < 3) {
                    assertTrue(source.message().contains("30 秒后自动重试"));
                    wakeWorkflow(run, "source");
                }
            }
            assertNull(workflowService.recent(project).getFirst().artifactId());
        } finally {
            ReflectionTestUtils.setField(assetImports, "downloader", original);
        }
    }

    @Test
    @Transactional
    void workspaceReusesUploadedSpkAndPublishesOnlyAfterApproval() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        byte[] bytes = spk("1.0-1", "workflow-upload-fixture");
        SpkArtifactDto artifact = packageStore.upload(new MockMultipartFile("file", bytes));
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"SPK upload workflow","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String path = projects + "/" + project + "/workflow";
        String graph = """
        {"scheduled":false,"steps":[
          {"id":"upload","kind":"RESOURCE","value":"UPLOAD","after":[],
            "values":{"inputs":[{"name":"artifactId","type":"STRING","literal":"%s"}],"outputs":[]}},
          {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["upload"]},
          {"id":"approval","kind":"APPROVAL","after":["verify"]},
          {"id":"publish","kind":"PUBLISH","after":["approval"]}]}
        """.formatted(artifact.getId());
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(graph.replace("\"after\":[\"verify\"]",
                        "\"after\":[\"upload\"]"))).andExpect(status().isBadRequest());
        mvc.perform(put(path)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(graph)).andExpect(status().isOk());
        UpstreamWorkflowDto.Run rejected = workflowService.startForEvent(project,
            "upload-rejected");
        for (int index = 0; index < 3; index++) workflowService.executeNext();
        UpstreamWorkflowDto.Run decided = workflowService.decide(project,
            rejected.id(),
            "approval",
            "admin",
            new UpstreamWorkflowDto.ApprovalDecision(false, "Release rejected"));
        assertEquals("SKIPPED",
            decided
                .nodes()
                .stream()
                .filter(node -> node.id().equals("publish"))
                .findFirst()
                .orElseThrow()
                .state());
        assertEquals("DRAFT",
            packageStore.find(artifact.getId(), false).getState());
        UpstreamWorkflowDto.Run run = workflowService.startForEvent(project,
            "upload-once");
        assertEquals(run.id(),
            workflowService.startForEvent(project, "upload-once").id());
        for (int index = 0; index < 3; index++) workflowService.executeNext();
        assertEquals("WAITING", matrixNode(project, "approval").state());
        assertEquals("DRAFT",
            packageStore.find(artifact.getId(), false).getState());
        mvc.perform(authenticatedPost("/api/admin/packages/" + artifact.getId() + "/approve",
                session,
                token)).andExpect(status().isOk());
        wakeWorkflow(run.id(), "approval");
        workflowService.executeNext();
        workflowService.executeNext();
        assertEquals("PUBLISHED",
            packageStore.find(artifact.getId(), false).getState());
        assertEquals(artifact.getSha256(),
            matrixNode(project, "upload").outputs().get("sha256").asText());
        mvc.perform(get("/downloads/" + artifact.getId() + ".spk"))
            .andExpect(status().isOk())
            .andExpect(content().bytes(bytes));
    }

    private UpstreamWorkflowDto.Approval automatic(String id, String firmware) {
        return new UpstreamWorkflowDto.Approval(UpstreamWorkflowDto.Approval.Mode.AUTO,
            id,
            firmware,
            null,
            null,
            null,
            null,
            null,
            true);
    }

    @Test
    void refusesStaleApprovalAndRechecksEvidenceAtPublication() throws Exception {
        String id = "policy-runtime-regression";
        SpkArtifactDto item = packageStore.upload(new MockMultipartFile("file", spk("1.0-12", id)));
        packageStore.state(item.getId(), "APPROVED", "admin");
        List<String> inputs = List.of(item.getId());
        assertTrue(publication
                .publish("test-rules",
                    inputs,
                    List.of(automatic("other", null)))
                .contains("ID"));
        MockHttpSession session = login();
        Cookie cookie = csrfCookie();
        String path = "/api/admin/packages/" + item.getId() + "/runtime-checks";
        for (String result : List.of("PASSED", "FAILED")) {
            mvc.perform(authenticatedPost(path, session, cookie)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"sha256":"%s","firmware":"7.4-90080","result":"%s","notes":"Runtime change"}
                        """.formatted(item.getSha256(), result))).andExpect(status().isOk());
        }
        assertTrue(publication
                .publish("test-rules",
                    inputs,
                    List.of(automatic(id, "7.4-90080")))
                .contains("验证失败"));
        assertEquals("APPROVED",
            packageStore.find(item.getId(), false).getState());
    }

    @Test
    void rollsBackFirstArchitectureWhenSecondPublicationConflicts() throws Exception {
        String id = "policy-architecture-regression";
        String info = """
        package="%s"
        version="1.0-33"
        arch="%s"
        os_min_ver="7.0-40000"
        displayname="Matrix"
        description="Release fixture"
        maintainer="Matrix"
        startable="no"
        """;
        List<String> ids = new java.util.ArrayList<>();
        for (String arch : List.of("armv8", "geminilake", "x86_64")) {
            SpkArtifactDto item = packageStore.upload(new MockMultipartFile("file",
                    spkWithInfo(info.formatted(id, arch))));
            packageStore.state(item.getId(), "APPROVED", "admin");
            ids.add(item.getId());
        }
        String reason = publication.publish("test-rollback",
            ids,
            List.of(automatic(id, null)));
        assertTrue(reason.contains("冲突"));
        for (String item : ids)
            assertEquals("APPROVED", packageStore.find(item, false).getState());
        try {
            assertEquals(null,
                publication.publish("test-retry",
                    ids.subList(0, 2),
                    List.of(automatic(id, null))));
            assertEquals(null,
                publication.publish("test-receipt",
                    ids.subList(0, 2),
                    List.of(automatic(id, null))));
            for (String item : ids.subList(0, 2))
                assertEquals("PUBLISHED",
                    packageStore.find(item, false).getState());
        } finally {
            for (String item : ids.subList(0, 2))
                if ("PUBLISHED".equals(packageStore.find(item, false).getState())) packageStore.state(item, "UNLISTED", "admin");
        }
    }

    @Test
    @Transactional
    void waitingAutomaticApprovalResumesOnlyWithMatchingPassingRuntimeEvidence() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String packageId = "workflow-runtime-approval-fixture";
        SpkArtifactDto artifact = packageStore.upload(new MockMultipartFile("file", spk("1.0-1", packageId)));
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Runtime approval fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String graph = """
        {"scheduled":false,"steps":[
          {"id":"upload","kind":"RESOURCE","value":"UPLOAD","after":[],
            "values":{"inputs":[{"name":"artifactId","type":"STRING","literal":"%s"}],"outputs":[]}},
          {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["upload"]},
          {"id":"approval","kind":"APPROVAL","after":["verify"],"settings":{
            "approval":{"mode":"AUTO","packageId":"%s","firmware":"7.4-90080"}}},
          {"id":"publish","kind":"PUBLISH","after":["approval"],"conditions":{"approval":"TRUE"}}]}
        """.formatted(artifact.getId(), packageId);
        mvc.perform(put(projects + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(graph)).andExpect(status().isOk());
        String run = workflowService.start(project).id();
        for (int index = 0; index < 3; index++) workflowService.executeNext();
        assertEquals("WAITING", matrixNode(project, "approval").state());

        String path =
            "/api/admin/packages/" + artifact.getId() + "/runtime-checks";
        String evidence = """
        {"sha256":"%s","firmware":"%s","result":"PASSED","notes":"Runtime fixture"}
        """;
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(evidence.formatted(artifact.getSha256(), "7.3-86009"))).andExpect(status().isOk());
        wakeWorkflow(run, "approval");
        workflowService.executeNext();
        assertEquals("WAITING", matrixNode(project, "approval").state());
        assertEquals("DRAFT",
            packageStore.find(artifact.getId(), false).getState());

        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(evidence.formatted(artifact.getSha256(), "7.4-90080"))).andExpect(status().isOk());
        wakeWorkflow(run, "approval");
        workflowService.executeNext();
        assertEquals("SUCCEEDED", matrixNode(project, "approval").state());
        workflowService.executeNext();
        assertEquals("PUBLISHED",
            packageStore.find(artifact.getId(), false).getState());
    }

    @Test
    @Transactional
    void independentBuildCanClaimManagedSpkRecipeOnlyOnWorkspaceCapableWorker() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"No Git build fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + project + "/pipelines";
        ObjectNode recipe = objectMapper
            .createObjectNode()
            .put("packageStep", "app")
            .put("packageInfo",
                """
                package="workspace-payload-fixture"
                version="1.0-1"
                arch="geminilake"
                os_min_ver="7.0-40000"
                description="Workspace build fixture"
                """)
            .put("serviceScript", "#!/bin/sh\nexit 0");
        recipe
            .putArray("stages")
            .addObject()
            .put("stepKey", "app")
            .put("name", "Prepare payload")
            .put("executor", "shell")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("command", "mkdir -p dist && printf ready > dist/status")
            .putArray("inputSteps");
        String revision = JsonPath.read(mvc
                .perform(authenticatedPost(pipelines, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(recipe.toString()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(pipelines + "/" + revision + "/approve",
                session,
                token)).andExpect(status().isOk());
        mvc.perform(put(projects + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"scheduled":false,"steps":[{"id":"build","kind":"BUILD_SPK","value":"%s","after":[]}]}
                    """.formatted(revision))).andExpect(status().isOk());
        UpstreamWorkflowDto.Run run = workflowService.start(project);
        workflowService.executeNext();
        String task = workflowService
            .readRun(project, run.id())
            .nodes()
            .getFirst()
            .buildId();
        assertNotNull(task);
        BuildClaimDto old = buildTaskService.claim(true,
            true,
            11,
            true,
            true,
            true,
            true,
            true,
            "workspace-worker");
        assertTrue(old == null || !task.equals(old.task().id()));
        if (old != null) {
            jdbcTemplate.update("UPDATE spk_build_tasks SET state='QUEUED', lease_id=NULL, lease_until=NULL WHERE id=?",
                old.task().id());
        }
        jdbcTemplate.update("UPDATE spk_build_tasks SET queued_at=? WHERE id=?",
            Instant.now().minusSeconds(120).toString(),
            task);
        BuildClaimDto supported = buildTaskService.claim(true,
            true,
            12,
            true,
            true,
            true,
            true,
            true,
            "workspace-worker");
        assertNotNull(supported);
        assertEquals(task, supported.task().id());
        assertEquals("WORKSPACE", supported.task().source());
        assertEquals("", supported.task().repository());
        assertEquals(revision, supported.pipeline().id());
    }

    @Test
    @Transactional
    void buildMatrixLoopsThroughTwoWorkerRecipesAndPublishesTheVerifiedSet() throws Exception {
        publishArchitectureLoop(false);
    }

    @Test
    @Transactional
    void explicitMatrixRequiresCompleteSetAndPreventsManualEarlyRelease() throws Exception {
        publishArchitectureLoop(true);
    }

    private void publishArchitectureLoop(boolean atomic) throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String root = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(root, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Fresh matrix workflow","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String recipes = "/api/admin/builds/projects/" + project + "/pipelines";
        List<String> builds = new ArrayList<>();
        List<String> packs = new ArrayList<>();
        List<String> architectures = atomic
            ? List.of("x86_64", "arm64")
            : List.of("geminilake", "armv8");
        for (String architecture : architectures) {
            builds.add(approveSplitRecipe(recipes,
                    """
                    {"template":"application","packageStep":"app","stages":[
                      {"stepKey":"app","name":"Assemble %s","executor":"shell","image":"sha256:%s",
                       "workDirectory":".","artifactPath":"dist","command":"mkdir -p dist","inputSteps":[]}
                    ]}
                    """.formatted(architecture, "a".repeat(64)),
                    session,
                    token));
            String info = """
            package="canvas-matrix-spk"
            version="1.0-1"
            arch="%s"
            os_min_ver="7.0-40000"
            description="Matrix fixture"
            """.formatted(architecture);
            packs.add(approveSplitRecipe(recipes,
                    objectMapper
                        .createObjectNode()
                        .put("template", "package")
                        .put("packageInfo", info)
                        .put("serviceScript", "#!/bin/sh\nexit 0")
                        .toString(),
                    session,
                    token));
        }
        String graph = """
        {"scheduled":false,"steps":[
          {"id":"matrix","kind":"FOR_EACH","after":[],"call":{
            "argument":["geminilake","armv8"],"concurrency":1,"steps":[
              {"id":"build","kind":"BUILD_APPLICATION","after":[],"settings":{"variants":[
                {"architecture":"geminilake","revision":"%s"},{"architecture":"armv8","revision":"%s"}]}},
              {"id":"pack","kind":"PACKAGE_SPK","after":["build"],"settings":{"variants":[
                {"architecture":"geminilake","revision":"%s"},{"architecture":"armv8","revision":"%s"}]},
                "values":{"inputs":[{"name":"application","type":"ARCHIVE",
                  "binding":{"stepId":"build","output":"archive"}}],"outputs":[]}},
              {"id":"verify","kind":"VERIFY_SPK","value":"7.4-90080","after":["pack"],
                "settings":{"checks":{"packageId":"canvas-matrix-spk"}}}
            ]}},
          {"id":"approve","kind":"APPROVAL","after":["matrix"],"settings":{
            "approval":{"mode":"AUTO","packageId":"canvas-matrix-spk"}}},
          {"id":"publish","kind":"PUBLISH","after":["approve"],"conditions":{"approve":"TRUE"}}]}
        """.formatted(builds.get(0), builds.get(1), packs.get(0), packs.get(1));
        if (atomic) graph = graph
            .replace("\"kind\":\"FOR_EACH\"",
                "\"kind\":\"FOR_EACH\",\"value\":\"SPK_MATRIX\"")
            .replace("geminilake", "x86_64")
            .replace("armv8", "arm64");
        mvc.perform(put(root + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(graph)).andExpect(status().isOk());
        String parent = workflowService.start(project).id();
        workflowService.executeNext();
        Path archiveDirectory = Files.createDirectory(directory.resolve("dependency-archives"));
        byte[] payload = packagePayload(false);
        String name =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)) + ".tar.gz";
        List<String> ids = new ArrayList<>();
        try {
            for (int index = 0; index < architectures.size(); index++) {
                String targetPlatform =
                    index == 0 ? "linux/amd64" : "linux/arm64";
                String child = workflowService
                    .children(project, parent, "matrix")
                    .get(index)
                    .id();
                workflowService.executeNext();
                prioritizeMatrixJobs(project);
                BuildClaimDto application = buildTaskService.claim(true,
                    true,
                    13,
                    true,
                    true,
                    true,
                    true,
                    false,
                    false,
                    false,
                    "spk-worker",
                    targetPlatform);
                assertNotNull(application);
                assertEquals(targetPlatform,
                    application.task().targetPlatform());
                assertEquals(builds.get(index), application.pipeline().id());
                finishSplitTask(application, payload, "upload-archive");
                wakeWorkflow(child, "build");
                workflowService.executeNext();
                workflowService.executeNext();
                prioritizeMatrixJobs(project);
                BuildClaimDto spk = buildTaskService.claim(true,
                    true,
                    13,
                    true,
                    true,
                    true,
                    true,
                    false,
                    false,
                    false,
                    "spk-worker",
                    targetPlatform);
                assertNotNull(spk);
                assertEquals(targetPlatform, spk.task().targetPlatform());
                assertEquals(packs.get(index), spk.pipeline().id());
                finishSplitTask(spk,
                    spkWithPayload(spk.pipeline().packageInfo(), null, payload),
                    "upload-spk");
                wakeWorkflow(child, "pack");
                workflowService.executeNext();
                workflowService.executeNext();
                UpstreamWorkflowDto.Run checked = workflowService.readRun(project,
                    child);
                assertEquals("SUCCEEDED", checked.state());
                ids.add(checked.nodes().getLast().artifactId());
                assertEquals(architectures.get(index),
                    packageStore.find(ids.getLast(), false).getArch());
                assertEquals("DRAFT",
                    packageStore.find(ids.getLast(), false).getState());
                if (atomic) {
                    assertThrows(UpstreamException.class, () ->
                        packageStore.state(ids.getLast(), "APPROVED", "admin"));
                }
                wakeWorkflow(parent, "matrix");
                workflowService.executeNext();
            }
            workflowService.executeNext();
            workflowService.executeNext();
            UpstreamWorkflowDto.Run completed = workflowService.readRun(project,
                parent);
            assertEquals("SUCCEEDED", completed.state());
            if (atomic) {
                for (int i = 0; i < 2; i++) {
                    assertEquals(ids.get(i),
                        completed
                            .nodes()
                            .getFirst()
                            .outputs()
                            .get("targets")
                            .get(i)
                            .path("artifactId")
                            .asText());
                    assertEquals(architectures.get(i),
                        completed
                            .nodes()
                            .getFirst()
                            .outputs()
                            .get("targets")
                            .get(i)
                            .path("architecture")
                            .asText());
                }
            }
            assertEquals(ids.get(0),
                completed
                    .nodes()
                    .getLast()
                    .outputs()
                    .get("artifactIds")
                    .get(0)
                    .asText());
            assertEquals(ids.get(1),
                completed
                    .nodes()
                    .getLast()
                    .outputs()
                    .get("artifactIds")
                    .get(1)
                    .asText());
            for (String id : ids)
                assertEquals("PUBLISHED",
                    packageStore.find(id, false).getState());
        } finally {
            Files.deleteIfExists(archiveDirectory.resolve(name));
            Files.delete(archiveDirectory);
        }
    }

    private String approveVersionRecipe(String id) throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        createOperationsProject(id);
        return approveSplitRecipe("/api/admin/builds/projects/" + id + "/pipelines",
            objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("packageInfo",
                    """
                    package="branch-version-check"
                    version="1.0-4"
                    arch="geminilake"
                    os_min_ver="7.0-40000"
                    description="Branch numbering"
                    """)
                .put("serviceScript", "#!/bin/sh\nexit 0")
                .toString(),
            session,
            token);
    }

    @Test
    @Transactional
    void separatesRevisionTagsOnTheSameCommitAndSharesTheVersionSequence() throws Exception {
        String project = UUID.randomUUID().toString();
        String recipe = approveVersionRecipe(project);
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setProjectId(project);
        run.setRevision(UUID.randomUUID().toString());
        String commit = "a".repeat(40);
        assertEquals("1.2.3-41",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-41"));
        assertEquals("1.2.3-42",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-42"));
        assertEquals("1.2.3-41",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-41"));
        assertEquals("1.2.3-42",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-42"));
        assertEquals("1.2.3-43",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3"));
        assertEquals("1.2.3-44",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-43"));
        assertEquals("1.2.3-44",
            packageVersions.reserveTag(run, commit, recipe, "1.2.3-43"));
        assertEquals(List.of(41, 42, 43),
            jdbcTemplate.queryForList("""
                SELECT tag_revision FROM spk_tag_versions
                WHERE project_id = ? AND workflow_revision = ? AND commit_sha = ?
                ORDER BY tag_revision
                """,
                Integer.class,
                project,
                run.getRevision(),
                commit));

        // 旧预约没有标签修订号，升级后仍占用原编号。新标签不可认领该预约。
        jdbcTemplate.update("""
            INSERT INTO spk_branch_versions (package_id, base, revision, project_id, workflow_revision, commit_sha)
            VALUES ('branch-version-check', '1.0', 7, ?, ?, ?)
            """,
            project,
            run.getRevision(),
            commit);
        assertEquals("1.0-8",
            packageVersions.reserveTag(run, commit, recipe, "1.0-7"));
        assertEquals("1.0-7", packageVersions.reserve(run, commit, recipe));
        assertEquals("1.0-7",
            packageVersions.reserveTag(run, commit, recipe, "1.0"));
        assertEquals("1.0-9",
            packageVersions.reserve(run, "b".repeat(40), recipe));
        assertEquals("1.0-8",
            packageVersions.reserveTag(run, commit, recipe, "1.0-7"));
    }

    @Test
    @Transactional
    void allocatesOneRevisionPerBranchCommitAcrossRetriesAndOlderArtifacts() throws Exception {
        String id = UUID.randomUUID().toString();
        String recipe = approveVersionRecipe(id);
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setProjectId(id);
        run.setRevision(UUID.randomUUID().toString());
        String first = "a".repeat(40);
        assertEquals("1.0-4", packageVersions.reserve(run, first, recipe));
        assertEquals("1.0-4", packageVersions.reserve(run, first, recipe));
        assertEquals("1.0-5",
            packageVersions.reserve(run, "b".repeat(40), recipe));
        packageStore.upload(new MockMultipartFile("file", spk("1.0-19", "branch-version-check")));
        assertEquals("1.0-20",
            packageVersions.reserve(run, "c".repeat(40), recipe));
        assertEquals("1.0-4", packageVersions.reserve(run, first, recipe));
        run.setRevision(UUID.randomUUID().toString());
        assertEquals("1.0-21", packageVersions.reserve(run, first, recipe));
        packageStore.upload(new MockMultipartFile("file", spk("5.3.1", "branch-version-check")));
        assertEquals("5.3.1-1",
            packageVersions.reserveTag(run, first, recipe, "5.3.1"));
        assertEquals("5.3.1-1",
            packageVersions.reserveTag(run, first, recipe, "5.3.1"));
        run.setRevision(UUID.randomUUID().toString());
        assertEquals("5.3.1-2",
            packageVersions.reserveTag(run, first, recipe, "5.3.1"));
        assertEquals("5.3.1-3",
            packageVersions.reserveTag(run, "b".repeat(40), recipe, "5.3.1"));
        assertEquals("5.3.1-3",
            packageVersions.reserveTag(run, "b".repeat(40), recipe, "5.3.1"));
        assertEquals("5.3.2-1",
            packageVersions.reserveTag(run, first, recipe, "5.3.2"));
        assertEquals("1.0-22",
            packageVersions.reserveTag(run, first, recipe, "1.0"));
        assertEquals("3.11.0-10095",
            packageVersions.reserveTag(run, first, recipe, "3.11.0-10095"));
        assertEquals("3.11.0-10095",
            packageVersions.reserveTag(run, first, recipe, "3.11.0-10095"));
        assertEquals("3.11.0-10096",
            packageVersions.reserveTag(run,
                "b".repeat(40),
                recipe,
                "3.11.0-10095"));
        assertEquals("3.11.0-10101",
            packageVersions.reserveTag(run,
                "c".repeat(40),
                recipe,
                "3.11.0-10101"));
        assertThrows(UpstreamException.class, () ->
            packageVersions.reserveTag(run, first, recipe, "3.11.0-0"));
        assertThrows(UpstreamException.class, () ->
            packageVersions.reserveTag(run, first, recipe, "5.3.1-rc"));
    }

    @Test
    @Transactional
    void automaticSetupActivatesHourlyReleaseAndRecoversOnce() throws Exception {
        exerciseAutomaticSetup(false, false);
    }

    @Test
    @Transactional
    void automaticSetupPublishesAfterRecovery() throws Exception {
        exerciseAutomaticSetup(true, false);
    }

    @Test
    void automaticSetupRollsBackWhenFallbackIsInvalid() throws Exception {
        exerciseAutomaticSetup(false, true);
    }

    private static final String OFFICIAL_PATTERN =
        "demoserver-synology72_{version}_x86_64.spk";
    private static final String OFFICIAL_FILE =
        "demoserver-synology72_4.10.3.0_x86_64.spk";
    private static final String OTHER_FILE =
        "demoserver-synology7_4.10.3.0_x86_64.spk";
    private static final String OFFICIAL_COMMIT = "a".repeat(40);
    private static final String SOURCE_MONITOR_RECIPE = """
    {"packageInfo":"package=\\"source-monitor\\"\\nversion=\\"4.10.3.0\\"\\narch=\\"x86_64\\"\\nos_min_ver=\\"7.4-90080\\"\\ndescription=\\"Fixture\\"\\n",
     "serviceScript":"#!/bin/sh\\nexit 0","packageStep":"app","stages":[{"stepKey":"app","name":"Build",
     "executor":"shell","image":"sha256:%s","workDirectory":".","command":"mkdir dist","artifactPath":"dist","inputSteps":[]}]}
    """.formatted("b".repeat(64));

    @Test
    @Transactional
    void automaticSetupTemplateKeepsPausedTagMonitorAndLeavesRecipesUnbound() throws Exception {
        String project = createMonitor("""
            {"name":"Source","repository":"https://github.com/example/source-template",
             "source":"LATEST_TAG","prefix":"synology-","assetPattern":"","minute":17}
            """);
        UpstreamWorkflowDto original = workflowService.configuration(project);
        workflowService.save(project,
            new UpstreamWorkflowDto(false,
                original.revision(),
                original.steps(),
                original.intervalMinutes(),
                original.calendar(),
                original.entries(),
                true),
            "admin");
        JsonNode steps = readMonitorTemplate(project,
            "RESOURCE",
            "BUILD_APPLICATION",
            "PACKAGE_SPK",
            "VERIFY_SPK",
            "APPROVAL",
            "PUBLISH");
        assertEquals("GIT", steps.get(0).path("value").asText());
        assertEquals("", steps.get(1).path("value").textValue());
        assertEquals("", steps.get(2).path("value").textValue());
        assertTrue(steps.get(2).path("versionFromTag").asBoolean());
        JsonNode binding = steps.get(2).at("/values/inputs/0/binding");
        assertEquals(steps.get(1).get("id"), binding.get("stepId"));
        assertEquals("archive", binding.path("output").asText());
    }

    @Test
    @Transactional
    void automaticSetupTemplateUsesTheMonitorReleasePatternWithoutSaving() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        JsonNode steps = readMonitorTemplate(project,
            "RESOURCE",
            "VERIFY_SPK",
            "APPROVAL",
            "PUBLISH");
        assertEquals("PROJECT_RELEASE", steps.get(0).path("value").asText());
        JsonNode input = steps.get(0).at("/values/inputs/0");
        assertEquals("suffix", input.path("name").asText());
        assertEquals(OFFICIAL_PATTERN, input.path("literal").asText());
        assertEquals(OFFICIAL_PATTERN,
            upstreamProjectService.read(project).releaseAssetSuffix());
    }

    private JsonNode readMonitorTemplate(String project,
        String... kinds) throws Exception {
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        MockHttpSession session = login();
        UpstreamWorkflowDto saved = workflowService.configuration(project);
        assertNoSetupRecipes(project);
        assertTrue(workflowService.recent(project).isEmpty());
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(true));
        MockHttpServletResponse response = mvc
            .perform(get(path + "/template").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(false))
            .andExpect(jsonPath("$.data.revision").value(saved.revision()))
            .andExpect(jsonPath("$.data.scheduled").value(saved.scheduled()))
            .andExpect(jsonPath("$.data.tagOnly").value(saved.tagOnly()))
            .andExpect(jsonPath("$.data.steps[*].kind").value(contains(kinds)))
            .andReturn()
            .getResponse();
        JsonNode data = objectMapper
            .readTree(response.getContentAsByteArray())
            .path("data");
        assertEquals(objectMapper.valueToTree(saved.calendar()),
            data.get("calendar"));
        JsonNode steps = data.get("steps");
        assertTrue(steps
                .get(kinds.length - 2)
                .at("/settings/approval/mode")
                .isMissingNode());
        for (int i = 1; i < kinds.length; i++) {
            assertEquals(objectMapper.createArrayNode().add(steps.get(i - 1).get("id")),
                steps.get(i).get("after"));
        }
        assertEquals(saved, workflowService.configuration(project));
        assertNoSetupRecipes(project);
        assertTrue(workflowService.recent(project).isEmpty());
        return steps;
    }

    @Test
    @Transactional
    void automaticSetupTemplateRejectsCustomMultiStepAndUnconfiguredWorkflows() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        String path =
            "/api/admin/upstream/projects/" + project + "/workflow/template";
        MockHttpSession session = login();
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("ordinary").roles("USER"))).andExpect(status().isForbidden());
        for (String graph : List.of("""
            {"scheduled":true,"steps":[{"id":"resource","kind":"RESOURCE","value":"GIT","name":"定制检测","after":[]}]}
            """,
            """
            {"scheduled":true,"steps":[
             {"id":"resource","kind":"RESOURCE","value":"PROJECT_RELEASE","after":[],
              "values":{"inputs":[{"name":"suffix","type":"STRING","literal":".spk"}],"outputs":[]}},
             {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["resource"]}]}
            """)) {
            workflowService.save(project,
                objectMapper.readValue(graph, UpstreamWorkflowDto.class),
                "admin");
            UpstreamWorkflowDto saved = workflowService.configuration(project);
            mvc.perform(get(path).session(session))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0030080"));
            assertEquals(saved, workflowService.configuration(project));
        }
        workflowService.deleteConfiguration(project);
        mvc.perform(get(path).session(session)).andExpect(status().isConflict());
        assertNull(workflowService.configuration(project).revision());
        assertNoSetupRecipes(project);
        assertTrue(workflowService.recent(project).isEmpty());
    }

    @Test
    @Transactional
    void automaticSetupRejectsUnboundStandaloneChecksAndKeepsExistingLegacyChecks() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        UpstreamWorkflowDto draft = workflowService.completionTemplate(project);
        UpstreamException missing = assertThrows(UpstreamException.class, () ->
            workflowService.save(project, draft, "admin"));
        assertEquals("0030106", missing.getErrorCode());
        String legacy = """
        [{"id":"resource","kind":"RESOURCE","value":"PROJECT_RELEASE","after":[],
          "values":{"inputs":[{"name":"suffix","type":"STRING","literal":".spk"}],"outputs":[]}},
         {"id":"verify","kind":"VERIFY_SPK","value":"7.4-90080","after":["resource"]}]
        """;
        jdbcTemplate.update("UPDATE upstream_workflows SET steps_json=? WHERE project_id=?",
            legacy,
            project);
        sqlSession.clearCache();
        UpstreamWorkflowDto saved = workflowService.save(project,
            workflowService.configuration(project),
            "admin");
        assertEquals("verify", saved.steps().getLast().id());
        assertNull(saved.steps().getLast().targetArchitecture());
        ObjectNode graph = objectMapper.valueToTree(saved);
        ((ObjectNode) graph.at("/steps/1")).put("id", "newVerify");
        UpstreamWorkflowDto replacement = objectMapper.treeToValue(graph,
            UpstreamWorkflowDto.class);
        UpstreamException replaced = assertThrows(UpstreamException.class, () ->
            workflowService.save(project, replacement, "admin"));
        assertEquals("0030106", replaced.getErrorCode());
    }

    @Test
    @Transactional
    void automaticSetupPublishesTheAlreadyDetectedOfficialSpkOnce() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(true));
        byte[] bytes = spk("4.10.3.0-1", "DemoServer");
        String digest =
            "sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        UpstreamCheckDto check = checkSetupRelease(project,
            digest,
            bytes.length,
            OTHER_FILE,
            OFFICIAL_FILE);
        assertTrue(workflowService.enqueueScheduled(project, check));
        workflowService.executeNext();
        UpstreamWorkflowDto.Run detected = workflowService
            .recent(project)
            .getFirst();
        assertEquals("SUCCEEDED", detected.state());
        assertEquals(1, detected.steps().size());
        assertNull(detected.artifactId());
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        String body = officialSetup(monitor.revision(),
            digest,
            OFFICIAL_PATTERN);
        mvc.perform(authenticatedPost(path + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0030106"));
        assertEquals(monitor, workflowService.configuration(project));
        setupVerificationTarget();
        mvc.perform(authenticatedPost(path + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(false))
            .andExpect(jsonPath("$.data.scheduled").value(true))
            .andExpect(jsonPath("$.data.steps.length()").value(4))
            .andExpect(jsonPath("$.data.steps[0].value").value("PROJECT_RELEASE"))
            .andExpect(jsonPath("$.data.steps[0].values.inputs[0].literal").value(OFFICIAL_PATTERN))
            .andExpect(jsonPath("$.data.steps[1].kind").value("VERIFY_SPK"))
            .andExpect(jsonPath("$.data.steps[1].settings.checks.packageId").value("DemoServer"))
            .andExpect(jsonPath("$.data.steps[2].kind").value("APPROVAL"))
            .andExpect(jsonPath("$.data.steps[2].settings.approval.mode").value("AUTO"))
            .andExpect(jsonPath("$.data.steps[2].settings.approval.packageId").value("DemoServer"))
            .andExpect(jsonPath("$.data.steps[3].kind").value("PUBLISH"));
        UpstreamWorkflowDto config = workflowService.configuration(project);
        assertNotEquals(monitor.revision(), config.revision());
        assertEquals(monitor.calendar(), config.calendar());
        assertEquals(2, workflowService.recent(project).size());
        UpstreamWorkflowDto.Run queued = workflowService
            .recent(project)
            .getFirst();
        assertEquals("QUEUED", queued.state());
        assertEquals(config.revision(), queued.revision());
        assertEquals(detected.ref(), queued.ref());
        runReleaseSteps(bytes);
        UpstreamWorkflowDto.Run published = workflowService.readRun(project,
            queued.id());
        assertEquals("SUCCEEDED", published.state());
        SpkArtifactDto artifact = packageStore.find(published.artifactId(),
            false);
        assertEquals("PUBLISHED", artifact.getState());
        assertEquals("DemoServer", artifact.getPackageId());
        assertEquals(digest, "sha256:" + artifact.getSha256());
        assertNull(workflowService.readRun(project, detected.id()).artifactId());
        mvc.perform(authenticatedPost(path + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(officialSetup(config.revision(), digest, OFFICIAL_PATTERN))).andExpect(status().isConflict());
        assertTrue(workflowService.enqueueScheduled(project, check));
        assertEquals(2, workflowService.recent(project).size());
        assertEquals(config, workflowService.configuration(project));
        assertNoSetupRecipes(project);
    }

    @Test
    @Transactional
    void queuedOnboardingReturnsOneReceiptThenEnablesAndStartsOnce() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        String digest = "sha256:" + "b".repeat(64);
        checkSetupRelease(project, digest, 1234, OTHER_FILE, OFFICIAL_FILE);
        String revision = workflowService.configuration(project).revision();
        UpstreamWorkflowSetupDto request = objectMapper.readValue(officialSetup(revision, digest, OFFICIAL_PATTERN),
            UpstreamWorkflowSetupDto.class);
        setupVerificationTarget();
        WorkflowOnboardingDto accepted = onboarding.submit(project,
            request,
            "admin");
        assertEquals(accepted, onboarding.submit(project, request, "admin"));
        assertEquals("PENDING", accepted.state());
        MockHttpSession session = login();
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.onboarding.id").value(accepted.id()))
            .andExpect(jsonPath("$.data.onboarding.requestJson").doesNotExist());
        assertTrue(workflowService.recent(project).isEmpty());
        onboarding.applyNext();
        onboarding.applyNext();
        assertEquals("ENABLED", onboarding.receipt(project).state());
        assertEquals(1, workflowService.recent(project).size());
        assertEquals("QUEUED",
            workflowService.recent(project).getFirst().state());
        assertNull(jdbcTemplate.queryForObject("SELECT request_json FROM upstream_workflow_onboarding WHERE project_id=?",
                String.class,
                project));
    }

    @Test
    @Transactional
    void approvedRecipeGrantStartsAnIndependentManualTargetWorkflow() throws Exception {
        String target = createSetupMonitor("");
        checkSetupRelease(target, null, 0);
        String source = createMonitor("""
            {"name":"Template","repository":"https://github.com/example/template","source":"RELEASE",
              "prefix":"","assetPattern":"","minute":10}
            """);
        BuildPipelineRequest draft = objectMapper.readValue(SOURCE_MONITOR_RECIPE.replace("x86_64", "armv8"),
            BuildPipelineRequest.class);
        BuildPipelineDto version = onboardingPipelines.create(source,
            draft.toDraft(source));
        onboardingPipelines.approve(source, version.id(), "admin");
        onboardingPipelines.publishRecipe("shared",
            source,
            version.id(),
            "admin");
        String root = "/api/admin/upstream/projects/";
        String grantPath = root + source + "/workflow/recipe-grants";
        String targetPath = root + target + "/workflow";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        MvcResult response = mvc
            .perform(authenticatedPost(grantPath, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper
                            .createObjectNode()
                            .put("recipeKey", "shared")
                            .put("version", 1)
                            .put("targetId", target)
                            .toString()))
            .andExpect(status().isOk())
            .andReturn();
        String grant = JsonPath.read(response.getResponse().getContentAsString(),
            "$.data.issued[0].id");
        mvc.perform(get(targetPath + "/recipe-grants/" + grant).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(version.id()));
        ObjectNode input = objectMapper
            .createObjectNode()
            .put("commitSha", OFFICIAL_COMMIT)
            .put("expectedRevision",
                workflowService.configuration(target).revision())
            .put("startNow", true)
            .put("approvalMode", "MANUAL");
        input
            .putObject("reuse")
            .put("grantId", grant)
            .put("packageInfo",
                draft.packageInfo().replace("source-monitor", "new-service"));
        mvc.perform(authenticatedPost(targetPath + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(input.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[4].settings.approval.mode").value("MANUAL"));
        BuildPipelineDto created = onboardingPipelines.list(target).getFirst();
        assertNotEquals(version.id(), created.id());
        assertEquals(version.stages(), created.stages());
        assertEquals(version.serviceScript(), created.serviceScript());
        assertEquals(1, workflowService.recent(target).size());
        assertTrue(workflowService.recent(source).isEmpty());
    }

    @Test
    @Transactional
    void automaticSetupSelectsAnOfficialSpkWithoutAnExistingWorkflow() throws Exception {
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Official","repository":"https://github.com/example/official","source":"RELEASE"}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String digest = "sha256:" + "b".repeat(64);
        checkSetupRelease(project, digest, 1234, OTHER_FILE, OFFICIAL_FILE);
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        MockHttpSession session = login();
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(false));
        setupVerificationTarget();
        ObjectNode setup = (ObjectNode) objectMapper.readTree(officialSetup(null, digest, OFFICIAL_PATTERN));
        Cookie token = csrfCookie();
        for (int invalid : List.of(-1, 60)) {
            mvc.perform(authenticatedPost(path + "/initialize", session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(setup.put("minute", invalid).toString())).andExpect(status().isBadRequest());
        }
        assertNull(workflowService.configuration(project).revision());
        assertTrue(workflowService.recent(project).isEmpty());
        mvc.perform(authenticatedPost(path + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(setup.put("minute", 40).toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.calendar.frequency").value("HOURLY"))
            .andExpect(jsonPath("$.data.calendar.minute").value(40))
            .andExpect(jsonPath("$.data.steps.length()").value(4))
            .andExpect(jsonPath("$.data.steps[0].value").value("PROJECT_RELEASE"))
            .andExpect(jsonPath("$.data.steps[1].targetArchitecture").value("geminilake"))
            .andExpect(jsonPath("$.data.steps[1].settings.checks.targetModel").value("synology_geminilake_920+"))
            .andExpect(jsonPath("$.data.steps[0].values.inputs[0].literal").value(OFFICIAL_PATTERN));
        assertEquals(1, workflowService.recent(project).size());
        assertNoSetupRecipes(project);
    }

    @Test
    @Transactional
    void automaticSetupRequiresTheCurrentRevisionAndRejectsCustomizedDetection() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        String digest = "sha256:" + "b".repeat(64);
        checkSetupRelease(project, digest, 1234, OFFICIAL_FILE);
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        for (String request : List.of(officialSetup(null, digest, OFFICIAL_PATTERN),
            officialSetup(UUID.randomUUID().toString(),
                digest,
                OFFICIAL_PATTERN))) {
            mvc.perform(authenticatedPost(path + "/initialize", session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request)).andExpect(status().isConflict());
            assertEquals(monitor, workflowService.configuration(project));
        }
        workflowService.save(project,
            objectMapper.readValue("""
                {"scheduled":true,"steps":[{"id":"resource","name":"自定义检测","kind":"RESOURCE","value":"GIT","after":[]}]}
                """,
                UpstreamWorkflowDto.class),
            "admin");
        UpstreamWorkflowDto custom = workflowService.configuration(project);
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(false));
        mvc.perform(authenticatedPost(path + "/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(officialSetup(custom.revision(), digest, OFFICIAL_PATTERN))).andExpect(status().isConflict());
        assertEquals(custom, workflowService.configuration(project));
        assertTrue(workflowService.recent(project).isEmpty());
        assertNoSetupRecipes(project);
    }

    @Test
    @Transactional
    void automaticSetupRejectsChangedOrUnverifiableReleaseAssets() throws Exception {
        String project = createSetupMonitor(".spk");
        String digest = "sha256:" + "b".repeat(64);
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        String body = officialSetup(monitor.revision(), digest, ".spk");
        String path =
            "/api/admin/upstream/projects/" + project + "/workflow/initialize";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        checkSetupRelease(project, null, 1234, OFFICIAL_FILE);
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isConflict());
        checkSetupRelease(project, digest, 1234, OTHER_FILE, OFFICIAL_FILE);
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isConflict());
        checkSetupRelease(project, digest, 1234, OFFICIAL_FILE);
        for (String key : List.of("recipe", "fallback")) {
            ObjectNode mixed = (ObjectNode) objectMapper.readTree(body);
            mixed.set(key, objectMapper.readTree(SOURCE_MONITOR_RECIPE));
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mixed.toString())).andExpect(status().isBadRequest());
        }
        for (String request : List.of(body.replace(OFFICIAL_COMMIT, "c".repeat(40)),
            body.replace(OFFICIAL_FILE, OTHER_FILE),
            body.replace("\"4.10.3.0\"", "\"4.10.3.1\""),
            body.replace(digest, "sha256:" + "d".repeat(64)),
            officialSetup(monitor.revision(), digest, OFFICIAL_PATTERN))) {
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request))
                .andExpect(status().is4xxClientError())
                .andExpect(jsonPath("$.code").value("1"));
        }
        assertEquals(monitor, workflowService.configuration(project));
        assertEquals(".spk",
            upstreamProjectService.read(project).releaseAssetSuffix());
        assertTrue(workflowService.recent(project).isEmpty());
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT count(*) FROM upstream_imports WHERE project_id=?",
                Integer.class,
                project));
        assertNoSetupRecipes(project);
    }

    private void runReleaseSteps(byte[] bytes) {
        Object downloader = ReflectionTestUtils.getField(assetImports,
            "downloader");
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    assertEquals(OFFICIAL_FILE, asset.name());
                    Files.write(target, bytes);
                }
            });
        try {
            for (int index = 0; index < 4; index++) {
                workflowService.executeNext();
            }
        } finally {
            ReflectionTestUtils.setField(assetImports,
                "downloader",
                downloader);
        }
    }

    @Test
    @Transactional
    void monitorCanRequireManualApprovalBeforePublication() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        byte[] bytes = spk("4.10.3.0-1", "DemoServer");
        String digest =
            "sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        setupVerificationTarget();
        checkSetupRelease(project, digest, bytes.length, OFFICIAL_FILE);
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        String path =
            "/api/admin/upstream/projects/" + project + "/workflow/initialize";
        ObjectNode setup = (ObjectNode) objectMapper.readTree(officialSetup(monitor.revision(), digest, OFFICIAL_PATTERN));
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(setup.put("approvalMode", "AI").toString())).andExpect(status().isBadRequest());
        assertEquals(monitor, workflowService.configuration(project));
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(setup.put("approvalMode", "MANUAL").toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scheduled").value(true))
            .andExpect(jsonPath("$.data.steps[2].settings.approval.mode").value("MANUAL"))
            .andExpect(jsonPath("$.data.steps[3].kind").value("PUBLISH"));
        assertEquals(monitor.calendar(),
            workflowService.configuration(project).calendar());
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(setup.put("approvalMode", "AUTO").toString())).andExpect(status().isConflict());
        assertEquals(1, workflowService.recent(project).size());
        runReleaseSteps(bytes);
        UpstreamWorkflowDto.Run pending = workflowService
            .recent(project)
            .getFirst();
        assertEquals("WAITING", pending.state());
        assertEquals("WAITING", pending.nodes().get(2).state());
        assertEquals("DRAFT",
            packageStore.find(pending.artifactId(), false).getState());
    }

    @Test
    @Transactional
    void automaticSetupDoesNotOverridePausedPublication() throws Exception {
        String project = createSetupMonitor(OFFICIAL_PATTERN);
        String digest = "sha256:" + "d".repeat(64);
        checkSetupRelease(project, digest, 1234, OFFICIAL_FILE);
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        packageStore.pauseAutomaticPublication("DemoServer", "admin");
        mvc.perform(authenticatedPost("/api/admin/upstream/projects/" +
                    project +
                    "/workflow/initialize",
                login(),
                csrfCookie())
                .contentType(MediaType.APPLICATION_JSON)
                .content(officialSetup(monitor.revision(), digest, OFFICIAL_PATTERN)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0030084"));
        assertTrue(packageStore.automaticPublicationPaused("DemoServer"));
        assertEquals(monitor, workflowService.configuration(project));
        assertTrue(workflowService.recent(project).isEmpty());
        assertNoSetupRecipes(project);
    }

    @Test
    @Transactional
    void matchesAdminNodeAndInitializesSourceWithItsPinnedWorkerScript() throws Exception {
        String project = createSetupMonitor("");
        checkSetupRelease(project, null, 0);
        String projects = "/api/admin/upstream/projects/" + project;
        String library = "/api/admin/upstream/workflow-node-types";
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String image = "registry.example.org/tools@sha256:" + "e".repeat(64);
        String draft = """
        {"name":"Native script","script":{"image":"%s","workDirectory":"app","runtime":"npm","command":"build:offline"},
          "contract":{"onboarding":{"matchFiles":["custom.build","package-lock.json"],"architecture":"x86_64",
            "artifactPath":"out","startCommand":"./out/server","port":8080}}}
        """.formatted(image);
        mvc.perform(authenticatedPost(library, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("\"onboarding\":",
                        "\"fileOutput\":true,\"onboarding\":")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0030102"));
        MvcResult result = mvc
            .perform(authenticatedPost(library, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.contract.onboarding.dataDirectory").value("data"))
            .andReturn();
        String id = JsonPath.read(result.getResponse().getContentAsString(),
            "$.data.id");
        // 其他节点的历史坏数据不应阻断本次分析。
        MvcResult broken = mvc
            .perform(authenticatedPost(library, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.replace("Native script", "Broken script")))
            .andExpect(status().isOk())
            .andReturn();
        String brokenId = JsonPath.read(broken.getResponse().getContentAsString(),
            "$.data.id");
        jdbcTemplate.update("UPDATE upstream_workflow_node_contracts SET contract_json=? WHERE template_id=?",
            "{",
            brokenId);
        String endpoint = projects + "/analysis";
        Object git = ReflectionTestUtils.getField(upstreamAnalysis, "git");
        ReflectionTestUtils.setField(upstreamAnalysis,
            "git",
            new HttpsGitVersionLookup() {
                @Override
                public BuildFiles buildFiles(String url,
                    String sha,
                    GitRepositoryAccessDto access) {
                    assertEquals(OFFICIAL_COMMIT, sha);
                    return new BuildFiles(List.of(),
                        Map.of(),
                        List.of(),
                        false,
                        Set.of("app/custom.build", "app/package-lock.json"));
                }
            });
        JsonNode match;
        try {
            MvcResult report = mvc
                .perform(authenticatedPost(endpoint, session, token).param("commitSha",
                        OFFICIAL_COMMIT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.onboardingMatches.length()").value(1))
                .andExpect(jsonPath("$.data.onboardingMatches[0].id").value(id))
                .andExpect(jsonPath("$.data.onboardingMatches[0].script.runtime").value("shell"))
                .andExpect(jsonPath("$.data.onboardingMatches[0].script.image").value(image))
                .andExpect(jsonPath("$.data.onboardingMatches[0].onboarding.port").value(8080))
                .andReturn();
            match = objectMapper
                .readTree(report.getResponse().getContentAsByteArray())
                .at("/data/onboardingMatches/0");
            mvc.perform(get(endpoint)
                    .session(session)
                    .param("commitSha", OFFICIAL_COMMIT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.analysis.onboardingMatches").isEmpty());
        } finally {
            ReflectionTestUtils.setField(upstreamAnalysis, "git", git);
        }
        assertTrue(workflowService.recent(project).isEmpty());
        JsonNode script = match.path("script");
        assertTrue(script.path("command").asText().contains("name='build:offline'"));
        ObjectNode request = objectMapper
            .createObjectNode()
            .put("commitSha", OFFICIAL_COMMIT)
            .put("expectedRevision",
                workflowService.configuration(project).revision())
            .put("startNow", true);
        JsonNode recipe = objectMapper.readTree(SOURCE_MONITOR_RECIPE);
        ObjectNode stage = (ObjectNode) recipe.at("/stages/0");
        stage
            .put("image", script.path("image").asText())
            .put("workDirectory", script.path("workDirectory").asText())
            .put("command", script.path("command").asText())
            .put("artifactPath", match.at("/onboarding/artifactPath").asText());
        request.set("recipe", recipe);
        mvc.perform(authenticatedPost(projects + "/workflow/initialize", session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[1].kind").value("BUILD_APPLICATION"))
            .andExpect(jsonPath("$.data.steps[4].settings.approval.mode").value("AUTO"))
            .andExpect(jsonPath("$.data.steps[5].kind").value("PUBLISH"));
        assertEquals("QUEUED",
            workflowService.recent(project).getFirst().state());
    }

    @Test
    @Transactional
    void automaticSetupConvertsSourceMonitorAndKeepsItsSchedule() throws Exception {
        String project = createSetupMonitor("");
        UpstreamCheckDto check = checkSetupRelease(project, null, 0);
        assertTrue(workflowService.enqueueScheduled(project, check));
        workflowService.executeNext();
        assertEquals("SUCCEEDED",
            workflowService.recent(project).getFirst().state());
        UpstreamWorkflowDto monitor = workflowService.configuration(project);
        String body = """
        {"commitSha":"%s","expectedRevision":"%s","startNow":true,"recipe":%s}
        """.formatted(OFFICIAL_COMMIT,
            monitor.revision(),
            SOURCE_MONITOR_RECIPE.replace("x86_64", "armv8"));
        mvc.perform(authenticatedPost("/api/admin/upstream/projects/" +
                    project +
                    "/workflow/initialize",
                login(),
                csrfCookie())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.monitorOnly").value(false))
            .andExpect(jsonPath("$.data.steps.length()").value(6))
            .andExpect(jsonPath("$.data.steps[0].value").value("GIT"))
            .andExpect(jsonPath("$.data.steps[1].kind").value("BUILD_APPLICATION"))
            .andExpect(jsonPath("$.data.steps[2].kind").value("PACKAGE_SPK"))
            .andExpect(jsonPath("$.data.steps[3].kind").value("VERIFY_SPK"))
            .andExpect(jsonPath("$.data.steps[3].targetArchitecture").value("armv8"))
            .andExpect(jsonPath("$.data.steps[4].settings.approval.mode").value("AUTO"))
            .andExpect(jsonPath("$.data.steps[5].kind").value("PUBLISH"));
        UpstreamWorkflowDto config = workflowService.configuration(project);
        assertNotEquals(monitor.revision(), config.revision());
        assertEquals(monitor.calendar(), config.calendar());
        assertEquals(2, workflowService.recent(project).size());
        assertEquals(config.revision(),
            workflowService.recent(project).getFirst().revision());
    }

    private String createSetupMonitor(String pattern) throws Exception {
        return createMonitor("""
            {"name":"Official","repository":"https://github.com/example/official","source":"RELEASE",
             "prefix":"","assetPattern":"%s","minute":40}
            """.formatted(pattern));
    }

    private void setupVerificationTarget() {
        long now = System.currentTimeMillis();
        jdbcTemplate.update("""
            INSERT INTO spk_devices(id,name,environment,group_name,host,fallback_host,port,username,auth_type,
                timeout_seconds,enabled,sync_minutes,last_attempt_at,last_sync_at,revision,snapshot_json)
            VALUES('setup-target','setup-target','TEST','','test.invalid','',22,'tester','PASSWORD',10,1,0,?,?,0,
                '{"model":"synology_geminilake_920+","architecture":"geminilake","dsmVersion":"7.4-90080"}')
            """,
            now,
            now);
        // JDBC 插入设备后刷新同一事务内的 MyBatis 查询，避免同一毫秒复用空目标列表。
        sqlSession.clearCache();
    }

    private String officialSetup(String revision,
        String digest,
        String pattern) {
        ObjectNode body = objectMapper
            .createObjectNode()
            .put("commitSha", OFFICIAL_COMMIT)
            .put("startNow", true);
        if (revision != null) body.put("expectedRevision", revision);
        body.putObject("release")
            .put("packageId", "DemoServer")
            .put("ref", "4.10.3.0")
            .put("assetName", OFFICIAL_FILE)
            .put("digest", digest)
            .put("pattern", pattern);
        return body.toString();
    }

    private UpstreamCheckDto checkSetupRelease(String project,
        String digest,
        int size,
        String... names) {
        ObjectNode release = objectMapper
            .createObjectNode()
            .put("tag_name", "4.10.3.0");
        for (String name : names) {
            release
                .withArray("assets")
                .addObject()
                .put("name", name)
                .put("size", size)
                .put("digest", digest)
                .put("browser_download_url",
                    "https://github.com/example/official/releases/download/4.10.3.0/" +
                        name);
        }
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer api = MockRestServiceServer.bindTo(builder).build();
        String url = "https://api.github.com/repos/example/official";
        api.expect(requestTo(url + "/releases/latest")).andRespond(withSuccess(release.toString(), MediaType.APPLICATION_JSON));
        api.expect(requestTo(url + "/git/ref/tags/4.10.3.0")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(OFFICIAL_COMMIT),
                MediaType.APPLICATION_JSON));
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            UpstreamCheckDto check = upstreamProjectService.check(project);
            api.verify();
            return check;
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
    }

    private void assertNoSetupRecipes(String project) {
        assertEquals(0,
            jdbcTemplate.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions WHERE project_id=?",
                Integer.class,
                project));
    }

    @Test
    @Transactional
    void schedulesDetectionOnlyAndFollowsTheMatchingOfficialSpk() throws Exception {
        String request = """
        {"name":"Official SPK","repository":"https://github.com/example/releases",
        "source":"RELEASE","prefix":"","assetPattern":"server-synology72_{version}_x86_64.spk","minute":40}
        """;
        String project = createMonitor(request);
        UpstreamWorkflowDto config = workflowService.configuration(project);
        assertTrue(config.scheduled());
        assertEquals(40, config.calendar().minute());
        assertEquals("Asia/Shanghai", config.calendar().zone());
        assertEquals(1, config.steps().size());
        assertTrue(config.steps().getFirst().detectsSource());
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer api = MockRestServiceServer.bindTo(builder).build();
        String url = "https://api.github.com/repos/example/releases";
        List<String> versions = List.of("4.10.3.0", "4.10.3.0", "4.10.3.1");
        for (String version : versions) {
            ObjectNode release = objectMapper.createObjectNode();
            release.put("tag_name", version);
            for (String variant : List.of("synology",
                "synology7",
                "synology72",
                "beta-synology72")) {
                String file =
                    "server-" + variant + "_" + version + "_x86_64.spk";
                release
                    .withArray("assets")
                    .addObject()
                    .put("name", file)
                    .put("size", 1234)
                    .put("digest", "sha256:" + "b".repeat(64))
                    .put("browser_download_url",
                        "https://github.com/example/releases/releases/download/" +
                            version +
                            "/" +
                            file);
            }
            api.expect(requestTo(url + "/releases/latest")).andRespond(withSuccess(release.toString(), MediaType.APPLICATION_JSON));
            api.expect(requestTo(url + "/git/ref/tags/" + version)).andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted("b".repeat(40)),
                    MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            for (String version : versions) {
                workflowService.dispatchCalendarSchedules(workflowService
                        .configuration(project)
                        .calendar()
                        .nextCheckAt());
                workflowService.executeNext();
                UpstreamCandidateDto candidate = upstreamProjectService
                    .latestCheck(project)
                    .candidate();
                assertEquals(version, candidate.ref());
                assertEquals(1, candidate.assets().size());
                assertEquals("server-synology72_" + version + "_x86_64.spk",
                    candidate.assets().getFirst().name());
                assertEquals("SUCCEEDED",
                    workflowService.recent(project).getFirst().state());
                assertNull(workflowService.recent(project).getFirst().artifactId());
            }
            assertEquals(2, workflowService.recent(project).size());
            api.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
    }

    @Test
    @Transactional
    void monitorHonorsDeploymentOriginsAndSelectedProtocol() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String path = "/api/admin/upstream/forges";
        String settings = """
        {"origin":"https://forge.fixture.example:9443","provider":"GITLAB","revision":0}
        """;
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[1].provider").value("GIT"));
        mvc.perform(put(path)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(settings))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.provider").value("GITLAB"))
            .andExpect(jsonPath("$.data.revision").value(1));
        String request = """
        {"name":"New","repository":"https://forge.fixture.example:9443/org/team/tool",
        "source":"RELEASE","prefix":"prod-","assetPattern":"_amd64.spk","minute":17}
        """;
        String project = createMonitor(request);
        assertEquals("prod-",
            upstreamProjectService.read(project).releaseTagPrefix());
        assertEquals(1, workflowService.configuration(project).steps().size());
        mvc.perform(put(path)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(settings)).andExpect(status().isConflict());
        mvc.perform(authenticatedPost("/api/admin/upstream/projects/monitor",
                session,
                csrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace(":9443", ""))).andExpect(status().isForbidden());
    }

    @Test
    @Transactional
    void restrictsTagMonitoringToTheCustomLineAndRejectsDuplicates() throws Exception {
        String request = """
        {"name":"Custom","repository":"https://github.com/example/book-custom",
        "source":"LATEST_TAG","prefix":"synology-","assetPattern":"","minute":10}
        """;
        String project = createMonitor(request);
        assertEquals("synology-",
            upstreamProjectService.read(project).refName());
        assertEquals(10,
            workflowService.configuration(project).calendar().minute());
        String path = "/api/admin/upstream/projects/monitor";
        mvc.perform(authenticatedPost(path, login(), csrfCookie())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace("book-custom", "BOOK-CUSTOM.git"))).andExpect(status().isConflict());
        mvc.perform(authenticatedPost(path, login(), csrfCookie())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.replace(":10}", ":60}"))).andExpect(status().isBadRequest());
        assertEquals(1, workflowService.configuration(project).steps().size());
    }

    private String createMonitor(String body) throws Exception {
        String path = "/api/admin/upstream/projects/monitor";
        MockHttpServletResponse response = mvc
            .perform(authenticatedPost(path, login(), csrfCookie())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.includePrereleases").value(false))
            .andReturn()
            .getResponse();
        return objectMapper
            .readTree(response.getContentAsByteArray())
            .path("data")
            .path("id")
            .asText();
    }

    @Test
    @Transactional
    void changeOnlyCronAvoidsRedownloadingUnchangedBranchAcrossRevisions() throws Exception {
        String repo = "https://github.com/example/branch";
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Branch policy","repository":"%s","source":"BRANCH","refName":"main"}
                    """.formatted(repo),
                    UpstreamProjectDto.class))
            .id();
        String graph = """
        {"scheduled":true,
         "entries":[{"id":"daily","mode":"CRON","name":"每日检测","roots":["step"],"enabled":true,
                     "calendar":{"frequency":"DAILY","hour":9,"minute":0,"zone":"Asia/Shanghai"}}],
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
           "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("a".repeat(64));
        UpstreamWorkflowDto current = workflowService.save(project,
            objectMapper.readValue(graph, UpstreamWorkflowDto.class),
            "admin");
        assertTrue(current.entries().getFirst().newVersionOnly());
        UpstreamCheckDto first = new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH", "main", "c".repeat(40)),
            "UNCHANGED",
            "2026-01-01T00:00:00Z",
            repo,
            null);
        assertTrue(workflowService.enqueueScheduled(project, first));
        assertTrue(workflowService.enqueueScheduled(project, first));
        assertEquals(1, workflowService.recent(project).size());
        jdbcTemplate.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE project_id=?",
            project);
        UpstreamWorkflowDto edited = workflowService.save(project,
            objectMapper.readValue(graph.replace("true\"", "echo ok\""),
                UpstreamWorkflowDto.class),
            "admin");
        assertFalse(current.revision().equals(edited.revision()));
        assertTrue(workflowService.enqueueScheduled(project, first));
        assertEquals(1, workflowService.recent(project).size());
        UpstreamCheckDto next = new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH", "main", "d".repeat(40)),
            "COMMIT_CHANGED",
            "2026-01-02T00:00:00Z",
            repo,
            null);
        assertTrue(workflowService.enqueueScheduled(project, next));
        assertEquals(2, workflowService.recent(project).size());
    }

    @Test
    @Transactional
    void retaggedReleaseHonorsPolicyAndShowsBothCommits() throws Exception {
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Release policy","repository":"https://github.com/example/retag","source":"RELEASE"}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String graph = """
        {"scheduled":true, "tagOnly":%s,
         "calendar":{"frequency":"HOURLY","minute":0,"zone":"Asia/Shanghai"},
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
           "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """;
        String image = "a".repeat(64);
        UpstreamWorkflowDto normal = objectMapper.readValue(graph.formatted(false, image),
            UpstreamWorkflowDto.class);
        UpstreamWorkflowDto tags = objectMapper.readValue(graph.formatted(true, image),
            UpstreamWorkflowDto.class);
        UpstreamWorkflowDto defaultPolicy = objectMapper.readValue(graph.formatted("null", image),
            UpstreamWorkflowDto.class);
        assertTrue(workflowService.save(project, defaultPolicy, "admin").tagOnly());
        String revision = workflowService
            .save(project, normal, "admin")
            .revision();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String url = "https://api.github.com/repos/example/retag";
        List<String> commits = List.of("a", "b", "b", "b", "c", "d");
        for (String sha : commits) {
            String tag = sha.equals("d") ? "v3.3.7" : "v3.3.6";
            upstream
                .expect(requestTo(url + "/releases/latest"))
                .andRespond(withSuccess("{\"tag_name\":\"" + tag + "\"}",
                        MediaType.APPLICATION_JSON));
            upstream
                .expect(requestTo(url + "/git/ref/tags/" + tag))
                .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                            sha.repeat(40) +
                            "\"}}",
                        MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            for (int index = 0; index < commits.size(); index++) {
                if (index == 1 || index == 4) {
                    assertEquals(revision,
                        workflowService.save(project, tags, "admin").revision());
                    assertTrue(workflowService.configuration(project).tagOnly());
                }
                if (index == 2) {
                    assertEquals(revision,
                        workflowService
                            .save(project, normal, "admin")
                            .revision());
                    assertFalse(workflowService.configuration(project).tagOnly());
                }
                workflowService.dispatchCalendarSchedules(workflowService
                        .configuration(project)
                        .calendar()
                        .nextCheckAt());
                if (index == 1 || index == 4) {
                    var held = deliveryHealth
                        .read()
                        .holds()
                        .stream()
                        .filter(h -> project.equals(h.project()))
                        .findFirst()
                        .orElseThrow();
                    assertEquals(commits.get(index).repeat(40),
                        held.currentSha());
                    assertEquals("COMMIT_CHANGED", held.reason());
                    deliveryHealth.resolve(project, held.token());
                }
                assertEquals(List.of(1, 1, 2, 2, 2, 3).get(index),
                    workflowService.recent(project).size());
                if (index == 0) {
                    jdbcTemplate.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE project_id=?",
                        project);
                }
            }
            assertEquals(2,
                workflowService
                    .scheduleHistory(project,
                        "",
                        "仅跟踪新标签",
                        "SKIPPED",
                        1,
                        10)
                    .total());
            List<UpstreamWorkflowDto.RunSummary> rows = workflowService
                .history(project, "", "", "CRON", "", 1, 10)
                .items();
            assertEquals("发现新版本", rows.getFirst().triggerReason());
            assertEquals("同版本源码变化", rows.get(1).triggerReason());
            assertEquals("a".repeat(40), rows.get(1).previousCommitSha());
            assertEquals("b".repeat(40), rows.get(1).commitSha());
            assertEquals("首次记录", rows.getLast().triggerReason());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
        }
    }

    @Test
    @Transactional
    void adaptsNewReleaseBeforeEnqueueAndKeepsBaseline() throws Exception {
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Adaptive","repository":"https://github.com/example/adaptive","source":"RELEASE"}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String sha = "c".repeat(40);
        String next = "e".repeat(40);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer api = MockRestServiceServer.bindTo(builder).build();
        String url = "https://api.github.com/repos/example/adaptive";
        for (String commit : List.of(sha, next)) {
            String ref = commit.equals(sha) ? "v1.2.3" : "v1.2.4";
            api.expect(requestTo(url + "/releases/latest")).andRespond(withSuccess("{\"tag_name\":\"" + ref + "\"}",
                    MediaType.APPLICATION_JSON));
            api.expect(requestTo(url + "/git/ref/tags/" + ref)).andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        commit +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        Object git = ReflectionTestUtils.getField(upstreamAnalysis, "git");
        ReflectionTestUtils.setField(github, "client", builder.build());
        ReflectionTestUtils.setField(upstreamAnalysis,
            "git",
            new HttpsGitVersionLookup() {
                @Override
                public BuildFiles buildFiles(String address,
                    String commit,
                    GitRepositoryAccessDto access) {
                    String text =
                        "FROM python:3.12\nWORKDIR /app\nENV PORT=8080\nEXPOSE 8080\nCMD [\"python3\",\"main.py\"]";
                    if (next.equals(commit)) text = text
                        .replace("main.py", "serve.py")
                        .replace("8080", "9090");
                    return new BuildFiles(List.of("Dockerfile"),
                        Map.of("Dockerfile", text),
                        List.of(),
                        false);
                }
            });
        try {
            upstreamProjectService.check(project);
            UpstreamAnalysisDto.Container container = upstreamAnalysis
                .analyze(project, sha)
                .containers()
                .getFirst();
            String command =
                "# sspks-cache=project\npython3 -I /sspks-native.py Dockerfile " +
                container.digest() +
                " app main.py --runtime python --bundle-runtime --compatible " +
                container.compatibleDigest() +
                "\n# sspks-adapt=" +
                sha +
                ":" +
                container.adaptationDigest();
            String body = """
            {"commitSha":"%s","recipe":{"packageInfo":"package=\\"adaptive\\"\\nversion=\\"1.2.3\\"\\narch=\\"x86_64\\"\\nos_min_ver=\\"7.4-90080\\"\\ndescription=\\"Fixture\\"\\nadminport=\\"8080\\"\\n",
            "serviceScript":"#!/bin/sh\\nexec env PORT=8080 ./sspks-run","packageStep":"app","stages":[{"stepKey":"app","name":"Build",
            "executor":"buildkit-shell","image":"sha256:%s","workDirectory":".","command":%s,"artifactPath":"sspks-native","inputSteps":[]}]}}
            """.formatted(sha,
                "b".repeat(64),
                objectMapper.writeValueAsString(command));
            mvc.perform(authenticatedPost("/api/admin/upstream/projects/" +
                        project +
                        "/workflow/initialize",
                    login(),
                    csrfCookie())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isOk());
            UpstreamWorkflowDto config = workflowService.configuration(project);
            String primary = config.steps().get(1).value();
            // 在应用与组包之间增加一个汇合节点，保留 application 归档的显式输入。
            ObjectNode edited = objectMapper.valueToTree(config);
            var steps = edited.withArray("steps");
            ObjectNode join = objectMapper
                .createObjectNode()
                .put("id", "joined")
                .put("kind", "MERGE")
                .put("value", "ALL");
            join.putArray("after")
                .add(config.steps().get(0).id())
                .add(config.steps().get(1).id());
            ((ObjectNode) steps.get(2)).withArray("after").add("joined");
            steps.insert(2, join);
            UpstreamWorkflowDto draft = objectMapper.treeToValue(edited,
                UpstreamWorkflowDto.class);
            var coverage = workflowService.adaptationCoverage(project, draft);
            assertEquals("CONTAINER", coverage.getFirst().strategy());
            assertEquals(List.of(config.steps().get(2).id()),
                coverage.getFirst().packages());
            config = workflowService.save(project, draft, "admin");
            assertEquals(7, config.steps().size());
            workflowService.dispatchCalendarSchedules(config.calendar().nextCheckAt());
            String run = workflowService.recent(project).getFirst().id();
            String snapshot = jdbcTemplate.queryForObject("SELECT steps_json FROM upstream_workflow_runs WHERE id=?",
                String.class,
                run);
            JsonNode nodes = objectMapper.readTree(snapshot);
            String bound = nodes.get(1).get("value").asText();
            assertFalse(primary.equals(bound));
            assertEquals("joined", nodes.get(2).get("id").asText());
            assertEquals(bound, nodes.get(3).get("value").asText());
            assertEquals(primary,
                workflowService.configuration(project).steps().get(1).value());
            assertTrue(jdbcTemplate
                    .queryForObject("SELECT command FROM spk_build_pipeline_stages WHERE revision_id=?",
                        String.class,
                        bound)
                    .contains("app serve.py"));
            assertTrue(jdbcTemplate
                    .queryForObject("SELECT service_script FROM spk_build_pipeline_revisions WHERE id=?",
                        String.class,
                        bound)
                    .contains("PORT=9090"));
            api.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            ReflectionTestUtils.setField(upstreamAnalysis, "git", git);
        }
    }

    private void exerciseAutomaticSetup(boolean recover,
        boolean invalid) throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Auto fixture","repository":"https://github.com/example/autosetup","source":"RELEASE"}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String commit = "d".repeat(40);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String api = "https://api.github.com/repos/example/autosetup";
        for (int i = 0; i < 2; i++) {
            if (recover && i == 1) {
                upstream
                    .expect(ExpectedCount.twice(),
                        requestTo(api + "/releases/tags/v1.2.3"))
                    .andRespond(withServerError());
                upstream
                    .expect(requestTo(api + "/git/commits/" + commit))
                    .andRespond(withSuccess("""
                            {"sha":"%s","message":"新增批量编辑\\n正文不随包公开"}
                            """.formatted(commit),
                            MediaType.APPLICATION_JSON));
            }
            upstream
                .expect(requestTo(api + "/releases/latest"))
                .andRespond(withSuccess("{\"tag_name\":\"v1.2.3\"}",
                        MediaType.APPLICATION_JSON));
            upstream
                .expect(requestTo(api + "/git/ref/tags/v1.2.3"))
                .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                            commit +
                            "\"}}",
                        MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            upstreamProjectService.check(project);
            String route =
                "/api/admin/upstream/projects/" +
                project +
                "/workflow/initialize";
            String recipe = """
            {"packageInfo":"package=\\"auto-fixture\\"\\nversion=\\"1.2.3\\"\\narch=\\"x86_64\\"\\nos_min_ver=\\"7.4-90080\\"\\ndescription=\\"Fixture\\"\\n",
            "serviceScript":"#!/bin/sh\\nexit 0","packageStep":"app","stages":[{"stepKey":"app","name":"Build",
            "executor":"shell","image":"sha256:%s","workDirectory":".","command":"mkdir dist","artifactPath":"dist","inputSteps":[]}]}
            """;
            String setup = """
            {"commitSha":"%s","startNow":%s,"recipe":%s,"fallback":%s}
            """.formatted(commit,
                recover,
                recipe.formatted("a".repeat(64)),
                recipe.formatted(invalid ? "invalid" : "b".repeat(64)));
            if (invalid) {
                mvc.perform(authenticatedPost(route, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(setup)).andExpect(status().isBadRequest());
                assertNull(workflowService.configuration(project).revision());
                assertEquals(0,
                    jdbcTemplate.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions WHERE project_id=?",
                        Integer.class,
                        project));
                return;
            }
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(setup))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scheduled").value(true))
                .andExpect(jsonPath("$.data.calendar.frequency").value("HOURLY"))
                .andExpect(jsonPath("$.data.steps[2].settings.changelogMode").value("UPSTREAM"))
                .andExpect(jsonPath("$.data.steps[4].settings.approval.mode").value("AUTO"));
            UpstreamWorkflowDto config = workflowService.configuration(project);
            UpstreamWorkflowDto.Step node = config.steps().get(1);
            assertNotNull(node.settings().fallbackRevision());
            if (recover) assertEquals(1,
                workflowService.recent(project).size());
            else workflowService.dispatchCalendarSchedules(config.calendar().nextCheckAt());
            String run = workflowService.recent(project).getFirst().id();
            workflowService.executeNext();
            for (String revision : List.of(node.value(),
                node.settings().fallbackRevision())) {
                prioritizeMatrixJobs(project);
                BuildClaimVo task = claimSplitTask();
                assertEquals(revision,
                    buildTaskService
                        .progress(task.task().id())
                        .task()
                        .pipelineRevisionId());
                assertEquals(commit, task.task().commitSha());
                if (recover &&
                    revision.equals(node.settings().fallbackRevision())) {
                    completeAutomaticSetup(project,
                        run,
                        node.id(),
                        config.steps().get(2).id(),
                        task);
                    break;
                }
                buildTaskService.finish(task.task().id(),
                    task.leaseId(),
                    null,
                    "custom-stage-1",
                    List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
                    null,
                    null,
                    null,
                    null,
                    null,
                    false);
                wakeWorkflow(run, node.id());
                workflowService.executeNext();
            }
            assertEquals(recover ? "SUCCEEDED" : "FAILED",
                matrixNode(project, node.id()).state());
            assertTrue(matrixNode(project, node.id())
                    .log()
                    .stream()
                    .anyMatch(line -> line.contains("备用配方")));
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(setup)).andExpect(status().isConflict());
            assertEquals(2,
                jdbcTemplate.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions WHERE project_id=?",
                    Integer.class,
                    project));
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            if (invalid) upstreamProjectService.delete(project, true);
        }
    }

    private void completeAutomaticSetup(String project,
        String run,
        String application,
        String packaging,
        BuildClaimVo task) throws Exception {
        Path archives = Files.createDirectory(directory.resolve("dependency-archives"));
        byte[] payload = packagePayload(false);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        try {
            finishSplitTask(task.task().id(),
                task.leaseId(),
                payload,
                "upload-archive");
            wakeWorkflow(run, application);
            workflowService.executeNext();
            workflowService.executeNext();
            prioritizeMatrixJobs(project);
            BuildClaimVo pack = claimSplitTask();
            assertEquals(digest, pack.applicationArchive());
            assertEquals("1.2.3-1", pack.packageVersion());
            assertTrue(pack
                    .pipeline()
                    .packageInfo()
                    .contains("changelog=\"新增批量编辑\""));
            assertTrue(matrixNode(project, packaging)
                    .log()
                    .stream()
                    .anyMatch(line -> line.contains("公开提交标题")));
            finishSplitTask(pack.task().id(),
                pack.leaseId(),
                spkWithPayload(pack
                        .pipeline()
                        .packageInfo()
                        .replace("version=\"1.2.3\"",
                            "version=\"" + pack.packageVersion() + "\""),
                    null,
                    payload),
                "upload-spk");
            wakeWorkflow(run, packaging);
            for (int i = 0; i < 4; i++) workflowService.executeNext();
            assertEquals("SUCCEEDED",
                workflowService.readRun(project, run).state());
            assertEquals("PUBLISHED",
                packageStore
                    .find(matrixNode(project, packaging).artifactId(), false)
                    .getState());
        } finally {
            Files.deleteIfExists(archives.resolve(digest + ".tar.gz"));
            Files.delete(archives);
        }
    }

    /**
     * 仅模拟上游响应和 Worker 的构建产物。使用真实验收工具核对归档，
     * 并验证同一份缺少启动入口的样本在要求进程检查时会被挡在审批之前。
     */
    @ParameterizedTest
    @CsvSource({
        "release-alpha,.,archive",
        "release-beta,src/cli,archive",
        "release-gamma,services/api,process",
    })
    @Transactional
    void scheduledSourceUpdateRequiresVerificationAndManualApproval(String packageId,
        String workDirectory,
        String required) throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String project = createMonitor("""
            {"name":"%s","repository":"https://github.com/example/%s",
             "source":"RELEASE","prefix":"","assetPattern":"","minute":17}
            """.formatted(packageId, packageId));
        String workflow =
            "/api/admin/upstream/projects/" + project + "/workflow";
        String api = "https://api.github.com/repos/example/" + packageId;
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String previous = "a".repeat(40);
        String commit = "b".repeat(40);
        expectRelease(upstream, api, "v1.0.0", previous);
        expectRelease(upstream, api, "v1.1.0", commit);
        upstream.expect(requestTo(api + "/releases/tags/v1.1.0")).andRespond(withSuccess("""
                {"tag_name":"v1.1.0","body":"合成更新"}
                """,
                MediaType.APPLICATION_JSON));
        expectRelease(upstream, api, "v1.1.0", commit);
        boolean blocked = "process".equals(required);
        if (!blocked) expectRelease(upstream, api, "v1.1.0", commit);
        byte[] payload = packagePayload(false, "1.1.0-1");
        Path archives = Files.createDirectory(directory.resolve("dependency-archives"));
        Object client = ReflectionTestUtils.getField(github, "client");
        Object tool = ReflectionTestUtils.getField(verificationService, "tool");
        Object toolsDirectory = ReflectionTestUtils.getField(tool,
            "toolsDirectory");
        try {
            ReflectionTestUtils.setField(github, "client", builder.build());
            ReflectionTestUtils.setField(tool,
                "toolsDirectory",
                Path.of("../worker").toRealPath());
            UpstreamWorkflowDto monitor = workflowService.configuration(project);
            workflowService.dispatchCalendarSchedules(monitor.calendar().nextCheckAt());
            workflowService.executeNext();
            assertEquals("SUCCEEDED",
                workflowService.recent(project).getFirst().state());
            assertEquals("v1.0.0",
                workflowService.recent(project).getFirst().ref());
            JsonNode recipe = objectMapper.readTree(SOURCE_MONITOR_RECIPE.replace("source-monitor",
                    packageId).replace("4.10.3.0", "1.0.0"));
            ObjectNode stage = (ObjectNode) recipe.at("/stages/0");
            stage
                .put("workDirectory", workDirectory)
                .put("command",
                    "mkdir dist && echo $SPK_PACKAGE_VERSION > dist/VERSION");
            mvc.perform(authenticatedPost(workflow + "/initialize", session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"commitSha":"%s","expectedRevision":"%s","startNow":false,
                         "approvalMode":"MANUAL","recipe":%s}
                        """.formatted(previous, monitor.revision(), recipe)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.scheduled").value(true));
            verificationService.save(project,
                0,
                objectMapper.readTree("""
                    {"mode":"AUTO","required":["%s"]}
                    """.formatted(required)),
                "admin");
            assertEquals(1, workflowService.recent(project).size());

            workflowService.dispatchCalendarSchedules(workflowService.configuration(project).calendar().nextCheckAt());
            UpstreamWorkflowDto.RunSummary run = workflowService
                .history(project, "", "", "CRON", "", 1, 10)
                .items()
                .getFirst();
            assertEquals("发现新版本", run.triggerReason());
            assertEquals("v1.1.0", run.ref());
            assertEquals(previous, run.previousCommitSha());
            assertEquals(commit, run.commitSha());
            byte[] spk = finishMonitoredBuild(project,
                run,
                workDirectory,
                payload);
            UpstreamWorkflowDto.Run candidate = workflowService.readRun(project,
                run.id());
            String id = candidate.nodes().get(2).artifactId();
            String decision =
                workflow +
                "/runs/" +
                run.id() +
                "/nodes/" +
                candidate.nodes().get(4).id() +
                "/decision";
            String download = "/downloads/" + id + ".spk";
            String catalog = "$.packages[?(@.package == '" + packageId + "')]";
            assertEquals("DRAFT", packageStore.find(id, false).getState());
            mvc.perform(get(download)).andExpect(status().isNotFound());
            mvc.perform(dsmQuery()).andExpect(jsonPath(catalog).isEmpty());
            Report report = verificationService
                .read(project)
                .reports()
                .getFirst();
            assertEquals(id, report.artifactId());
            assertEquals(run.id(), report.runId());
            assertNotNull(report.report(),
                report.message() + " 请确认验收工具使用 Python 3.12。");
            assertEquals(packageId, report.report().packageId());
            assertEquals("1.1.0-1", report.report().version());
            assertEquals(DigestUtils.sha256Hex(spk), report.report().sha256());
            assertEquals("STATIC", report.report().scope());
            assertTrue(report
                    .report()
                    .checks()
                    .stream()
                    .anyMatch(item ->
                            item.id().equals("archive") &&
                            item.status().equals("PASSED")));
            assertTrue(report
                    .report()
                    .checks()
                    .stream()
                    .anyMatch(item ->
                            item.id().equals("process") &&
                            item.status().equals("UNCOVERED")));
            if (blocked) {
                assertEquals("FAILED", report.status());
                assertTrue(report
                        .report()
                        .checks()
                        .stream()
                        .anyMatch(item ->
                                item.id().equals("coverage") &&
                                item.status().equals("FAILED")));
                assertEquals("FAILED", candidate.state());
                assertEquals("FAILED", candidate.nodes().get(3).state());
                assertEquals(0, candidate.nodes().get(4).attempts());
                assertEquals(0, candidate.nodes().get(5).attempts());
            } else {
                assertEquals("UNCOVERED", report.status());
                assertEquals("SUCCEEDED", candidate.nodes().get(3).state());
                assertEquals("WAITING", candidate.nodes().get(4).state());
                assertEquals("WAITING", candidate.state());
                workflowService.dispatchCalendarSchedules(workflowService
                        .configuration(project)
                        .calendar()
                        .nextCheckAt());
                assertEquals(2, workflowService.recent(project).size());
                mvc.perform(authenticatedPost(decision, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"approved":true,"note":"已确认此样本仅要求归档检查"}
                            """)).andExpect(status().isOk());
                assertEquals("APPROVED",
                    packageStore.find(id, false).getState());
                mvc.perform(get(download)).andExpect(status().isNotFound());
                workflowService.executeNext();
                assertEquals("SUCCEEDED",
                    workflowService.readRun(project, run.id()).state());
                mvc.perform(get(download))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(spk));
                mvc.perform(dsmQuery()).andExpect(jsonPath(catalog + ".version").value(contains("1.1.0-1")));
            }
            mvc.perform(authenticatedPost(decision, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"approved\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0030050"));
            workflowService.dispatchCalendarSchedules(workflowService.configuration(project).calendar().nextCheckAt());
            workflowService.executeNext();
            assertEquals(2, workflowService.recent(project).size());
            List<UpstreamWorkflowDto.ScheduleCheck> skipped = workflowService
                .scheduleHistory(project, "", "", "SKIPPED", 1, 10)
                .items();
            assertEquals(blocked ? 1 : 2, skipped.size());
            assertTrue(skipped
                    .stream()
                    .allMatch(check -> run.id().equals(check.runId())));
            assertEquals(2,
                jdbcTemplate.queryForObject("SELECT count(*) FROM spk_build_tasks WHERE project_id=?",
                    Integer.class,
                    project));
            assertEquals(blocked ? "DRAFT" : "PUBLISHED",
                packageStore.find(id, false).getState());
            assertEquals(blocked ? 0 : 1,
                jdbcTemplate.queryForObject("SELECT count(*) FROM spk_publication_events WHERE artifact_id=? AND new_state='PUBLISHED'",
                    Integer.class,
                    id));
            if (blocked) {
                mvc.perform(get(download)).andExpect(status().isNotFound());
                mvc.perform(dsmQuery()).andExpect(jsonPath(catalog).isEmpty());
            }
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            ReflectionTestUtils.setField(tool,
                "toolsDirectory",
                toolsDirectory);
            Files.deleteIfExists(archives.resolve(DigestUtils.sha256Hex(payload) + ".tar.gz"));
            Files.delete(archives);
        }
    }

    private void expectRelease(MockRestServiceServer upstream,
        String api,
        String tag,
        String commit) {
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess("{\"tag_name\":\"" + tag + "\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(api + "/git/ref/tags/" + tag))
            .andRespond(withSuccess(gitRef(commit), MediaType.APPLICATION_JSON));
    }

    private byte[] finishMonitoredBuild(String project,
        UpstreamWorkflowDto.RunSummary run,
        String workDirectory,
        byte[] payload) throws Exception {
        workflowService.executeNext();
        prioritizeMatrixJobs(project);
        BuildClaimVo build = claimSplitTask();
        assertEquals(project, build.task().projectId());
        assertEquals(run.commitSha(), build.task().commitSha());
        assertEquals(workDirectory,
            build.pipeline().stages().getFirst().workDirectory());
        assertEquals("1.1.0-1", build.packageVersion());
        finishSplitTask(build.task().id(),
            build.leaseId(),
            payload,
            "upload-archive");
        List<UpstreamWorkflowDto.Step> steps = workflowService
            .readRun(project, run.id())
            .steps();
        wakeWorkflow(run.id(), steps.get(1).id());
        workflowService.executeNext();
        workflowService.executeNext();
        prioritizeMatrixJobs(project);
        BuildClaimVo pack = claimSplitTask();
        assertEquals(project, pack.task().projectId());
        assertEquals(DigestUtils.sha256Hex(payload), pack.applicationArchive());
        assertEquals(build.packageVersion(), pack.packageVersion());
        byte[] bytes = spkWithPayload(pack
                .pipeline()
                .packageInfo()
                .replace("1.0.0", pack.packageVersion()),
            null,
            payload);
        finishSplitTask(pack.task().id(), pack.leaseId(), bytes, "upload-spk");
        wakeWorkflow(run.id(), steps.get(2).id());
        for (int n = 0; n < 3; n++) workflowService.executeNext();
        return bytes;
    }

    @Test
    @Transactional
    void scheduledReleaseRecoversAndPublishesOnlyOnce() throws Exception {
        for (String id : List.of("ffmpeg8", "Node.js_v22", "python314")) {
            String version = "ffmpeg8".equals(id) ? "8.1.2-3" : "1.0-1";
            SpkArtifactDto dependency = packageStore.upload(new MockMultipartFile("file", spk(version, id)));
            packageStore.state(dependency.getId(), "APPROVED", "admin");
            packageStore.state(dependency.getId(), "PUBLISHED", "admin");
        }
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        GitCredentialDto apiCredential = gitCredentialService.save(null,
            new GitCredentialDto(null,
                "workflow-api",
                "https://api.github.com",
                "fixture",
                true),
            "workflow-only-token");
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Recovery release","source":"RELEASE","repository":"https://github.com/example/scheduled",
                            "githubCredentialId":"%s"}
                            """.formatted(apiCredential.id())))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + project + "/pipelines";
        String buildRevision = approveSplitRecipe(pipelines,
            """
            {"template":"application","packageStep":"app","stages":[
              {"stepKey":"app","name":"Assemble","executor":"shell","image":"sha256:%s",
               "workDirectory":".","artifactPath":"dist","command":"test -s $SPK_RELEASE_ASSETS && test -n $SPK_PACKAGE_VERSION && mkdir -p dist","inputSteps":[]}
            ]}
            """.formatted("a".repeat(64)),
            session,
            token);
        String info = """
        package="scheduled-release-fixture"
        version="1.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Split workflow"
        install_dep_packages="ffmpeg8>=8.1.2-3:Node.js_v22:python314"
        """;
        String packageRevision = approveSplitRecipe(pipelines,
            objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("packageInfo", info)
                .put("serviceScript", "#!/bin/sh\nexit 0")
                .toString(),
            session,
            token);
        String workflow = """
        {"scheduled":true,
         "calendar":{"frequency":"DAILY","hour":7,"minute":0,"zone":"UTC"},
         "steps":[
          {"id":"source","kind":"DETECT","after":[]},
          {"id":"build","kind":"BUILD_APPLICATION","value":"%s","after":["source"]},
          {"id":"pack","kind":"PACKAGE_SPK","versionFromTag":true,"settings":{"incrementRevision":true},"value":"%s","after":["build"],"values":{
            "inputs":[{"name":"application","type":"ARCHIVE","binding":{"stepId":"build","output":"archive"}}],
            "outputs":[]}},
          {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["pack"],
            "settings":{"checks":{"packageId":"scheduled-release-fixture"}}},
          {"id":"approve","kind":"APPROVAL","after":["verify"],
            "settings":{"approval":{"mode":"AUTO","packageId":"scheduled-release-fixture"}}},
          {"id":"publish","kind":"PUBLISH","after":["approve"],"conditions":{"approve":"TRUE"}}
        ]}
        """.formatted(buildRevision, packageRevision);
        mvc.perform(put(projects + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(workflow)).andExpect(status().isOk());
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String api = "https://api.github.com/repos/example/scheduled";
        String commit = "b".repeat(40);
        upstream
            .expect(ExpectedCount.once(), requestTo(api + "/releases/latest"))
            .andExpect(request ->
                assertEquals("Bearer workflow-only-token",
                    request.getHeaders().getFirst("Authorization")))
            .andRespond(withServerError());
        for (int n = 0; n < 2; n++) {
            if (n == 1) {
                upstream
                    .expect(requestTo(api + "/releases/tags/v2.3.4"))
                    .andRespond(withSuccess("{\"tag_name\":\"v2.3.4\",\"body\":\"优化了检索速度。\"}",
                            MediaType.APPLICATION_JSON));
            }
            upstream
                .expect(requestTo(api + "/releases/latest"))
                .andExpect(request ->
                    assertEquals("Bearer workflow-only-token",
                        request.getHeaders().getFirst("Authorization")))
                .andRespond(withSuccess("""
                        {"tag_name":"v2.3.4","draft":false,"prerelease":false,"assets":[
                        {"name":"demo.spk","size":420,"digest":"sha256:%s","state":"uploaded",
                        "browser_download_url":"https://github.com/example/scheduled/releases/download/v2.3.4/demo.spk"},
                        {"name":"foreign.spk","size":1,"digest":"sha256:%s","state":"uploaded",
                        "browser_download_url":"https://github.com/example/other/releases/download/v2.3.4/foreign.spk"}]}
                        """.formatted("a".repeat(64), "b".repeat(64)),
                        MediaType.APPLICATION_JSON));
            upstream
                .expect(requestTo(api + "/git/ref/tags/v2.3.4"))
                .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                            commit +
                            "\"}}",
                        MediaType.APPLICATION_JSON));
        }
        Object client = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        Path archives = Files.createDirectory(directory.resolve("dependency-archives"));
        byte[] payload = packagePayload(false);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        try {
            long due = workflowService
                .configuration(project)
                .calendar()
                .nextCheckAt();
            workflowService.dispatchCalendarSchedules(due);
            assertTrue(workflowService.recent(project).isEmpty());
            MvcResult monitor = mvc
                .perform(get("/api/admin/workflow-runs/checks")
                        .session(session)
                        .param("outcome", "RETRYING")
                        .param("keyword", "Recovery release"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].projectId").value(project))
                .andExpect(jsonPath("$.data.items[0].retryAttempt").value(1))
                .andReturn();
            long retry = objectMapper
                .readTree(monitor.getResponse().getContentAsString())
                .at("/data/items/0/retryAt")
                .asLong();
            assertTrue(retry >= due + 60000);
            assertEquals(0,
                workflowService
                    .scheduleHistory(project, "", "", "FAILED", 1, 20)
                    .total());
            assertTrue(workerPolicies
                    .warnings()
                    .stream()
                    .anyMatch(item ->
                            "UPSTREAM_RETRY".equals(item.kind()) &&
                            "Recovery release".equals(item.project())));
            workflowService.dispatchCalendarSchedules(retry - 1);
            assertTrue(workflowService.recent(project).isEmpty());
            workflowService.dispatchCalendarSchedules(retry);
            workflowService.dispatchCalendarSchedules(retry);
            assertEquals(1, workflowService.recent(project).size());
            String run = workflowService.recent(project).getFirst().id();
            workflowService.executeNext();
            prioritizeMatrixJobs(project);
            BuildClaimVo build = claimSplitTask();
            assertEquals(project, build.task().projectId());
            assertEquals(commit, build.task().commitSha());
            assertEquals("2.3.4-1", build.packageVersion());
            assertEquals(1, build.releaseAssets().size());
            assertEquals("demo.spk", build.releaseAssets().getFirst().name());
            assertEquals("sha256:" + "a".repeat(64),
                build.releaseAssets().getFirst().digest());
            assertFalse(objectMapper
                    .writeValueAsString(build)
                    .contains("workflow-only-token"));
            finishSplitTask(build.task().id(),
                build.leaseId(),
                payload,
                "upload-archive");
            wakeWorkflow(run, "build");
            workflowService.executeNext();
            workflowService.executeNext();
            prioritizeMatrixJobs(project);
            BuildClaimVo pack = claimSplitTask();
            assertEquals(digest, pack.applicationArchive());
            assertEquals(build.packageVersion(), pack.packageVersion());
            assertTrue(pack.releaseAssets().isEmpty());
            assertEquals("2.3.4-1", pack.packageVersion());
            assertTrue(pack
                    .pipeline()
                    .packageInfo()
                    .contains("changelog=\"优化了检索速度。\""));
            assertEquals(pack.pipeline().packageInfo(),
                jdbcTemplate.queryForObject("SELECT package_info FROM spk_build_task_info WHERE task_id = ?",
                    String.class,
                    pack.task().id()));
            assertFalse(jdbcTemplate
                    .queryForObject("SELECT package_info FROM spk_build_pipeline_revisions WHERE id = ?",
                        String.class,
                        packageRevision)
                    .contains("changelog="));
            finishSplitTask(pack.task().id(),
                pack.leaseId(),
                spkWithPayload(pack
                        .pipeline()
                        .packageInfo()
                        .replace("1.0-1", pack.packageVersion()),
                    null,
                    payload),
                "upload-spk");
            wakeWorkflow(run, "pack");
            for (int n = 0; n < 4; n++) workflowService.executeNext();
            assertEquals("SUCCEEDED",
                workflowService.readRun(project, run).state());
            assertEquals("PUBLISHED",
                packageStore
                    .find(matrixNode(project, "pack").artifactId(), false)
                    .getState());
            assertEquals(pack.packageVersion(),
                workflowService
                    .history(project, "", "", "CRON", "", 1, 10)
                    .items()
                    .getFirst()
                    .spkVersion());
            mvc.perform(get("/api/admin/workflow-runs")
                    .session(session)
                    .param("projectId", project)
                    .param("state", "ALL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].run.spkVersion").value("2.3.4-1"))
                .andExpect(jsonPath("$.data.items[0].run.commitSha").value(commit));
            workflowService.dispatchCalendarSchedules(workflowService.configuration(project).calendar().nextCheckAt());
            assertEquals(1, workflowService.recent(project).size());
            assertEquals(1,
                workflowService
                    .scheduleHistory(project, "", "", "SKIPPED", 1, 20)
                    .total());
            assertEquals(0,
                workflowService
                    .scheduleHistory(project, "", "", "RETRYING", 1, 20)
                    .total());
            assertFalse(workerPolicies
                    .warnings()
                    .stream()
                    .anyMatch(item -> "Recovery release".equals(item.project())));
            assertEquals(0,
                workflowService
                    .scheduleHistory(project, "", "", "FAILED", 1, 20)
                    .total());
            mvc.perform(get("/api/admin/workflow-runs/checks")
                    .session(session)
                    .param("keyword", "Recovery release")
                    .param("outcome", "RETRIED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].outcome").value("FAILED"))
                .andExpect(jsonPath("$.data.items[0].retryOutcome").value("STARTED"));
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", client);
            Files.deleteIfExists(archives.resolve(digest + ".tar.gz"));
            Files.delete(archives);
        }
    }

    @Test
    @Transactional
    void splitBuildProducesAnArchiveAndSeparatePackagingTask() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Split workflow fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + project + "/pipelines";
        String buildRevision = approveSplitRecipe(pipelines,
            """
            {"template":"application","packageStep":"app","stages":[
              {"stepKey":"app","name":"Assemble","executor":"shell","image":"sha256:%s",
               "workDirectory":".","artifactPath":"dist","command":"mkdir -p dist","inputSteps":[]}
            ]}
            """.formatted("a".repeat(64)),
            session,
            token);
        String info = """
        package="split-workflow-fixture"
        version="1.0-1"
        arch="geminilake"
        os_min_ver="7.0-40000"
        description="Split workflow"
        install_dep_packages="ffmpeg8>=8.1.2-3:Node.js_v22:python314"
        """;
        String packageRevision = approveSplitRecipe(pipelines,
            objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("packageInfo", info)
                .put("serviceScript", "#!/bin/sh\nexit 0")
                .toString(),
            session,
            token);
        String workflow = """
        {"scheduled":false,"steps":[
          {"id":"build","kind":"BUILD_APPLICATION","value":"%s","after":[]},
          {"id":"pack","kind":"PACKAGE_SPK","value":"%s","after":["build"],"values":{
            "inputs":[{"name":"application","type":"ARCHIVE","binding":{"stepId":"build","output":"archive"}}],
            "outputs":[]}},
          {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["pack"]}
        ]}
        """.formatted(buildRevision, packageRevision);
        mvc.perform(put(projects + "/" + project + "/workflow")
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(workflow)).andExpect(status().isOk());
        UpstreamWorkflowDto.Run run = workflowService.start(project);
        workflowService.executeNext();
        String buildId = matrixNode(project, "build").buildId();
        assertNotNull(buildId);
        BuildClaimDto old = buildTaskService.claim(true,
            true,
            12,
            true,
            true,
            true,
            true,
            true,
            "spk-worker");
        assertTrue(old == null || !buildId.equals(old.task().id()));
        prioritizeMatrixJobs(project);
        BuildClaimVo build = claimSplitTask();
        assertEquals(buildId, build.task().id());
        assertTrue(build.applicationOnly());
        assertNull(build.applicationArchive());
        Path archiveDirectory = Files.createDirectory(directory.resolve("dependency-archives"));
        byte[] payload = packagePayload(false);
        String archiveName =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)) + ".tar.gz";
        try {
            finishSplitTask(build.task().id(),
                build.leaseId(),
                payload,
                "upload-archive");
            wakeWorkflow(run.id(), "build");
            workflowService.executeNext();
            UpstreamWorkflowDto.NodeRun completed = matrixNode(project,
                "build");
            assertEquals("SUCCEEDED", completed.state());
            assertNull(completed.artifactId());
            String sha = completed
                .outputs()
                .get("archive")
                .get("sha256")
                .asText();
            workflowService.executeNext();
            prioritizeMatrixJobs(project);
            BuildClaimVo pack = claimSplitTask();
            assertEquals(matrixNode(project, "pack").buildId(),
                pack.task().id());
            assertNotEquals(buildId, pack.task().id());
            assertFalse(pack.applicationOnly());
            assertEquals(sha, pack.applicationArchive());
            assertTrue(pack
                    .pipeline()
                    .packageInfo()
                    .contains("ffmpeg8>=8.1.2-3:Node.js_v22:python314"));
            finishSplitTask(pack.task().id(),
                pack.leaseId(),
                spkWithPayload(pack.pipeline().packageInfo(), null, payload),
                "upload-spk");
            wakeWorkflow(run.id(), "pack");
            workflowService.executeNext();
            workflowService.executeNext();
            assertEquals("SUCCEEDED", matrixNode(project, "verify").state());
            assertNotNull(matrixNode(project, "pack").artifactId());
        } finally {
            Files.deleteIfExists(archiveDirectory.resolve(archiveName));
            Files.delete(archiveDirectory);
        }
    }

    @Test
    @Transactional
    void localUploadQueuesPackagingWithTheExactArchiveAndVersion() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Local application fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String packageRevision = approveSplitRecipe("/api/admin/builds/projects/" + project + "/pipelines",
            objectMapper
                .createObjectNode()
                .put("template", "package")
                .put("packageInfo",
                    """
                    package="local-application-fixture"
                    version="1.0-1"
                    arch="geminilake"
                    os_min_ver="7.0-40000"
                    description="Local application fixture"
                    """)
                .put("serviceScript", "#!/bin/sh\nexit 0")
                .toString(),
            session,
            token);
        String workflow = projects + "/" + project + "/workflow";
        mvc.perform(put(workflow)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"scheduled":false,"steps":[
                      {"id":"upload","kind":"RESOURCE","value":"LOCAL_APPLICATION","after":[]},
                      {"id":"pack","kind":"PACKAGE_SPK","value":"%s","after":["upload"],"values":{
                        "inputs":[{"name":"application","type":"ARCHIVE","binding":{"stepId":"upload","output":"archive"}}],
                        "outputs":[]}}
                    ]}
                    """.formatted(packageRevision))).andExpect(status().isOk());
        Path archiveDirectory = Files.createDirectory(directory.resolve("dependency-archives"));
        byte[] payload = packagePayload(false);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        try {
            mvc.perform(authenticatedPost(workflow + "/runs", session, token)).andExpect(status().isBadRequest());
            mvc.perform(authenticatedPost(workflow + "/runs/application",
                    session,
                    token)
                    .param("version", "1.2-3")
                    .header("X-Dependency-SHA256", "0".repeat(64))
                    .contentType("application/gzip")
                    .content(payload)).andExpect(status().is4xxClientError());
            MvcResult started = mvc
                .perform(authenticatedPost(workflow + "/runs/application",
                        session,
                        token)
                        .param("version", "1.2-3")
                        .header("X-Dependency-SHA256", sha)
                        .contentType("application/gzip")
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
            String runId = JsonPath.read(started.getResponse().getContentAsString(),
                "$.data.id");
            workflowService.executeNext();
            assertEquals("SUCCEEDED", matrixNode(project, "upload").state());
            wakeWorkflow(runId, "pack");
            workflowService.executeNext();
            UpstreamWorkflowDto.NodeRun packaging = matrixNode(project, "pack");
            assertNotNull(packaging.buildId(), packaging.message());
            prioritizeMatrixJobs(project);
            BuildClaimVo work = claimSplitTask();
            assertNotNull(work);
            assertEquals(packaging.buildId(), work.task().id());
            assertEquals("1.2-3", work.packageVersion());
            assertTrue(work
                    .pipeline()
                    .packageInfo()
                    .contains("changelog=\"本次打包的 local-application-fixture 版本为 1.2-3。\""));
            assertEquals(sha, work.applicationArchive());
            assertEquals("", work.task().repository());
        } finally {
            Files.deleteIfExists(archiveDirectory.resolve(sha + ".tar.gz"));
            Files.delete(archiveDirectory);
        }
    }

    private BuildClaimVo claimSplitTask() throws Exception {
        MvcResult response = mvc
            .perform(post("/api/worker/builds/claim")
                    .param("platformPipeline", "true")
                    .param("spkVersionOverride", "true")
                    .param("pipelineSchemaVersion", "13")
                    .param("upgradeHooks", "true")
                    .param("heartbeat", "true")
                    .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.treeToValue(objectMapper
                .readTree(response.getResponse().getContentAsString())
                .path("data"),
            BuildClaimVo.class);
    }

    private String approveSplitRecipe(String path,
        String json,
        MockHttpSession session,
        Cookie token) throws Exception {
        String id = JsonPath.read(mvc
                .perform(authenticatedPost(path, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + id + "/approve", session, token)).andExpect(status().isOk());
        return id;
    }

    private void finishSplitTask(BuildClaimDto claim,
        byte[] bytes,
        String phase) throws Exception {
        finishSplitTask(claim.task().id(), claim.leaseId(), bytes, phase);
    }

    private void finishSplitTask(String taskId,
        String leaseId,
        byte[] bytes,
        String phase) throws Exception {
        mvc.perform(multipart("/api/worker/builds/" + taskId + "/finish")
                .file(new MockMultipartFile("file",
                        "fixture",
                        "application/octet-stream",
                        bytes))
                .param("leaseId", leaseId)
                .param("phaseTrace", "claimed:0", phase + ":1")
                .with(httpBasic("spk-worker", "0123456789abcdef".repeat(4))))
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.state").value("SUCCEEDED"));
    }

    @Test
    void scopedCronEntryRunsOnlyItsConnectedRootsAndKeepsOtherEntriesIndependent() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Branch trigger test","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String path = projects + "/" + id + "/workflow";
        String graph = """
        {"scheduled":false,"entries":[
            {"id":"two","name":"第二条分支","mode":"CRON","enabled":true,"roots":["b"],
             "calendar":{"frequency":"DAILY","hour":9,"minute":0,"zone":"Asia/Shanghai"}},
            {"id":"one","name":"第一条分支","mode":"CRON","enabled":true,"roots":["a"],
             "calendar":{"frequency":"DAILY","hour":8,"minute":0,"zone":"Asia/Shanghai"}}],
         "steps":[
            {"id":"a","kind":"SCRIPT","after":[],"script":{"image":"sha256:%s","workDirectory":".","command":"true"}},
            {"id":"b","kind":"SCRIPT","after":[],"script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64), "c".repeat(64));
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries.length()").value(2));
            UpstreamWorkflowDto saved = workflowService.configuration(id);
            long due = saved
                .entries()
                .stream()
                .mapToLong(entry -> entry.nextAt())
                .min()
                .orElseThrow();
            workflowService.dispatchCalendarSchedules(due);
            workflowService.dispatchCalendarSchedules(due);
            assertEquals(1, workflowService.recent(id).size());
            UpstreamWorkflowDto.Run cron = workflowService
                .recent(id)
                .getFirst();
            assertEquals(1,
                cron
                    .nodes()
                    .stream()
                    .filter(node -> node.state().equals("SKIPPED"))
                    .count());
            assertNotNull(cron.entryName());
            workflowService.dispatchCalendarSchedules(due + Duration.ofDays(1).toMillis());
            mvc.perform(get(path + "/runs/page")
                    .session(session)
                    .param("trigger", "CRON")
                    .param("entry", "one")
                    .param("page", "2")
                    .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.items[0].entryName").value("第一条分支"));

            UpstreamWorkflowDto.Run run = workflowService.startEntry(id,
                "one",
                "manual:test",
                false);
            assertEquals("第一条分支", run.entryName());
            assertEquals("SKIPPED",
                run
                    .nodes()
                    .stream()
                    .filter(node -> node.id().equals("b"))
                    .findFirst()
                    .orElseThrow()
                    .state());
            assertEquals(run.id(),
                workflowService.startEntry(id, "one", "manual:test", false).id());
        } finally {
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                id);
        }
    }

    @Test
    void genericApprovalWaitsForExplicitDecisionAndDoesNotRunTheDefaultApprovalBranchOnRejection() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Generic approval regression","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String path = projects + "/" + id + "/workflow";
        String graph = """
        {"scheduled":false,"steps":[
            {"id":"review","kind":"GATE","value":"确认执行","after":[]},
            {"id":"apply","kind":"SCRIPT","after":["review"],"script":{"image":"sha256:%s","workDirectory":".","command":"true"}},
            {"id":"reject","kind":"SCRIPT","after":["review"],"conditions":{"review":"FALSE"},
                "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64), "d".repeat(64));
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph)).andExpect(status().isOk());
            String run = workflowService.start(id).id();
            workflowService.executeNext();
            assertEquals("WAITING", workflowService.readRun(id, run).state());
            String decision = path + "/runs/" + run + "/nodes/review/decision";
            mvc.perform(authenticatedPost(decision, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}")).andExpect(status().isBadRequest());
            mvc.perform(authenticatedPost(decision, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"approved":false,"note":"拒绝执行"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodes[0].outputs.approved").value(false))
                .andExpect(jsonPath("$.data.nodes[1].state").value("SKIPPED"))
                .andExpect(jsonPath("$.data.nodes[2].state").value("PENDING"));
            mvc.perform(authenticatedPost(decision, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"approved":true}
                        """)).andExpect(status().isConflict());
        } finally {
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                id);
        }
    }

    @Test
    void configuredEdgesJoinTheSelectedBranchAndRepeatAnInlineRangeUntilItsOutputIsTrue() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String project = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Edge and loop fixture","source":"WORKSPACE","repository":""}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String path = projects + "/" + project + "/workflow";
        String graph = """
        {"scheduled":false,"steps":[
          {"id":"source","kind":"GATE","after":[]},
          {"id":"accepted","kind":"GATE","after":["source"],"routing":{"predicates":{
            "source":{"source":{"stepId":"source","output":"approved"},"comparison":"EQ","expected":true}}}},
          {"id":"rejected","kind":"GATE","after":["source"],"routing":{"predicates":{
            "source":{"source":{"stepId":"source","output":"approved"},"comparison":"EQ","expected":false}}}},
          {"id":"loop","kind":"REPEAT","after":["accepted","rejected"],"routing":{"join":"ALL"},
            "call":{"times":3,"untilTrue":true,"output":{"stepId":"review","output":"approved"},
              "steps":[{"id":"review","kind":"GATE","after":[]}]}}]}
        """;
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("\"expected\":true", "\"expected\":42"))).andExpect(status().isBadRequest());
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.steps[1].routing.predicates.source.expected").value(true))
                .andExpect(jsonPath("$.data.steps[3].call.steps[0].id").value("review"));
            String run = workflowService.start(project).id();
            workflowService.executeNext();
            workflowService.decide(project,
                run,
                "source",
                "admin",
                new UpstreamWorkflowDto.ApprovalDecision(true, null));
            workflowService.executeNext();
            assertEquals("SKIPPED",
                workflowService.readRun(project, run).nodes().get(2).state());
            workflowService.decide(project,
                run,
                "accepted",
                "admin",
                new UpstreamWorkflowDto.ApprovalDecision(true, null));
            workflowService.executeNext();
            for (int index = 0; index < 2; index++) {
                String child = workflowService
                    .children(project, run, "loop")
                    .get(index)
                    .id();
                workflowService.executeNext();
                workflowService.decide(project,
                    child,
                    "review",
                    "admin",
                    new UpstreamWorkflowDto.ApprovalDecision(index == 1, null));
                wakeWorkflow(run, "loop");
                workflowService.executeNext();
            }
            UpstreamWorkflowDto.Run completed = workflowService.readRun(project,
                run);
            assertEquals("SUCCEEDED", completed.state());
            assertEquals(2,
                workflowService.children(project, run, "loop").size());
            JsonNode results = completed
                .nodes()
                .get(3)
                .outputs()
                .get("results");
            assertFalse(results.get(0).asBoolean());
            assertTrue(results.get(1).asBoolean());
        } finally {
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                project);
        }
    }

    @Test
    void schedulePreviewUsesSavedIntervalAnchorAndCronTimeZone() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String path = "/api/admin/upstream/projects/schedule-preview";
        long first =
            System.currentTimeMillis() + Duration.ofMinutes(20).toMillis();
        String interval = """
        {"frequency":"INTERVAL","intervalMinutes":180,"zone":"UTC","nextCheckAt":%d}
        """.formatted(first);
        mvc.perform(authenticatedPost(path, session, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(interval))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(3))
            .andExpect(jsonPath("$.data[0]").value(first))
            .andExpect(jsonPath("$.data[1]").value(first + Duration.ofHours(3).toMillis()))
            .andExpect(jsonPath("$.data[2]").value(first + Duration.ofHours(6).toMillis()));
        String cron = """
        {"frequency":"CRON","cron":"0 10 */3 * * *","zone":"Asia/Shanghai"}
        """;
        MvcResult preview = mvc
            .perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(cron))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(3))
            .andReturn();
        List<Long> times = JsonPath.read(preview.getResponse().getContentAsString(),
            "$.data");
        ZonedDateTime local = Instant.ofEpochMilli(times.getFirst()).atZone(ZoneId.of("Asia/Shanghai"));
        assertEquals(0, local.getHour() % 3);
        assertEquals(10, local.getMinute());
        assertEquals(Duration.ofHours(3).toMillis(),
            times.get(1) - times.get(0));
        assertEquals(Duration.ofHours(3).toMillis(),
            times.get(2) - times.get(1));
        for (String invalid : List.of(interval.replace("180,", "0,"),
            interval.replace("180,", "1.9,"),
            cron.replace("0 10 */3 * * *", "0 0 0 31 2 *"))) {
            mvc.perform(authenticatedPost(path, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void mixedScheduleEntriesSkipMissedTicksWithoutLosingTheirPhase() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String id = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Mixed schedules","source":"WORKSPACE","repository":""}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String path = "/api/admin/upstream/projects/" + id + "/workflow";
        String graph = """
        {"scheduled":true,"calendar":{"frequency":"INTERVAL","intervalMinutes":180,"zone":"UTC"},
         "entries":[
            {"id":"clock","name":"按时钟","mode":"CRON","enabled":true,"roots":["step"],
             "calendar":{"frequency":"CRON","cron":"10 */3 * * *","zone":"Asia/Shanghai"}},
            {"id":"delay","name":"每五小时","mode":"CRON","enabled":true,"roots":["step"],
             "calendar":{"frequency":"INTERVAL","intervalMinutes":300,"zone":"UTC"}}],
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
            "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64));
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph)).andExpect(status().isOk());
            mvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.calendar.intervalMinutes").value(180))
                .andExpect(jsonPath("$.data.entries[0].calendar.cron").value("0 10 */3 * * *"))
                .andExpect(jsonPath("$.data.entries[1].calendar.intervalMinutes").value(300));
            UpstreamWorkflowDto saved = workflowService.configuration(id);
            long due = saved.calendar().nextCheckAt();
            long extra = saved.entries().get(1).nextAt();
            long late = due + Duration.ofHours(25).toMillis();
            assertFalse(upstreamScheduleService.claim(id, late));
            workflowService.dispatchCalendarSchedules(late);
            workflowService.dispatchCalendarSchedules(late);
            assertEquals(3, workflowService.recent(id).size());
            UpstreamWorkflowDto advanced = workflowService.configuration(id);
            assertEquals(due + Duration.ofHours(27).toMillis(),
                advanced.calendar().nextCheckAt());
            assertEquals(extra + Duration.ofHours(25).toMillis(),
                advanced.entries().get(1).nextAt());
            long clock = advanced.entries().getFirst().nextAt();
            assertTrue(clock > late && clock <= late + Duration.ofHours(3).toMillis());
            ZonedDateTime local = Instant.ofEpochMilli(clock).atZone(ZoneId.of("Asia/Shanghai"));
            assertEquals(0, local.getHour() % 3);
            assertEquals(10, local.getMinute());

            // 无效的额外入口必须回滚同次编辑的默认间隔，原样重存也不能重置下次执行时间。
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph
                            .replace("180,", "240,")
                            .replace("10 */3", "99 */3"))).andExpect(status().isBadRequest());
            assertEquals(advanced.calendar(),
                workflowService.configuration(id).calendar());
            workflowService.save(id, advanced, "admin");
            UpstreamWorkflowDto unchanged = workflowService.configuration(id);
            assertEquals(advanced.calendar(), unchanged.calendar());
            assertEquals(advanced.entries(), unchanged.entries());
        } finally {
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                id);
        }
    }

    @Test
    void calendarScheduleRunsWorkspaceOnSelectedWeekdays() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Calendar workspace","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String path = projects + "/" + id + "/workflow";
        String graph = """
        {"scheduled":true,"intervalMinutes":7,
         "calendar":{"frequency":"WEEKLY","hour":9,"minute":25,"weekdays":[3,1],"zone":"Asia/Shanghai"},
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
            "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64));
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("[3,1]", "[]"))).andExpect(status().isBadRequest());
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.calendar.cron").value("0 25 9 * * 1,3"));
            UpstreamWorkflowDto settings = workflowService.configuration(id);
            long due = settings.calendar().nextCheckAt();
            ZonedDateTime local = Instant.ofEpochMilli(due).atZone(ZoneId.of("Asia/Shanghai"));
            assertTrue(List.of(1, 3).contains(local.getDayOfWeek().getValue()));
            assertEquals(9, local.getHour());
            assertEquals(25, local.getMinute());
            workflowService.dispatchWorkspaceSchedules(due - 1);
            workflowService.dispatchCalendarSchedules(due - 1);
            assertTrue(workflowService.recent(id).isEmpty());
            workflowService.dispatchCalendarSchedules(due + 4800);
            workflowService.dispatchCalendarSchedules(due + 4800);
            assertEquals(1, workflowService.recent(id).size());
            ZonedDateTime following = local.plusDays(local.getDayOfWeek().getValue() == 1 ? 2 : 5);
            assertEquals(following.toInstant().toEpochMilli(),
                workflowService.configuration(id).calendar().nextCheckAt());
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("\"scheduled\":true",
                            "\"scheduled\":false"))).andExpect(status().isOk());
            workflowService.dispatchCalendarSchedules(following.toInstant().toEpochMilli());
            assertEquals(1, workflowService.recent(id).size());
        } finally {
            jdbcTemplate.update("DELETE FROM upstream_schedules WHERE project_id = ?",
                id);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                id);
        }
    }

    @Test
    @Transactional
    void scheduledCheckMustNotRunAnEditedWorkflowWithAnOldResult() throws Exception {
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Edited during check","repository":"https://github.com/example/changed",
                     "source":"BRANCH","refName":"main","fallbackBranch":""}
                    """,
                    UpstreamProjectDto.class))
            .id();
        String graph = """
        {"scheduled":true,
         "calendar":{"frequency":"DAILY","hour":7,"minute":0,"zone":"UTC"},
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
            "script":{"image":"sha256:%s","workDirectory":".","command":"%s"}}]}
        """;
        String image = "d".repeat(64);
        UpstreamWorkflowDto initial = workflowService.save(project,
            objectMapper.readValue(graph.formatted(image, "true"),
                UpstreamWorkflowDto.class),
            "admin");
        UpstreamWorkflowDto edited = objectMapper.readValue(graph.formatted(image, "echo changed"),
            UpstreamWorkflowDto.class);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String ref =
            "https://api.github.com/repos/example/changed/git/ref/heads/main";
        String body = """
        {"object":{"type":"commit","sha":"%s"}}
        """.formatted("e".repeat(40));
        upstream.expect(requestTo(ref)).andRespond(request -> {
            workflowService.save(project, edited, "admin");
            return withSuccess(body, MediaType.APPLICATION_JSON).createResponse(request);
        });
        upstream
            .expect(requestTo(ref))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            workflowService.dispatchCalendarSchedules(initial.calendar().nextCheckAt());
            assertTrue(workflowService.recent(project).isEmpty());
            assertEquals(1,
                workflowService
                    .scheduleHistory(project, "", "配置已变更", "SKIPPED", 1, 5)
                    .total());
            workflowService.dispatchCalendarSchedules(workflowService.configuration(project).calendar().nextCheckAt());
            assertEquals(1, workflowService.recent(project).size());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
        }
    }

    @Test
    @Transactional
    void lateResponseCannotEnqueueAfterAnInterruptedCheckWasReplaced() throws Exception {
        String project = upstreamProjectService
            .save(null,
                objectMapper.readValue("""
                    {"name":"Interrupted fixture","repository":"https://github.com/example/late",
                     "source":"BRANCH","refName":"main","fallbackBranch":""}
                    """,
                    UpstreamProjectDto.class))
            .id();
        UpstreamWorkflowDto flow = workflowService.save(project,
            objectMapper.readValue("""
                {"scheduled":true,
                 "calendar":{"frequency":"DAILY","hour":7,"minute":0,"zone":"UTC"},
                 "steps":[{"id":"step","kind":"SCRIPT","after":[],
                    "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
                """.formatted("d".repeat(64)),
                UpstreamWorkflowDto.class),
            "admin");
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String ref =
            "https://api.github.com/repos/example/late/git/ref/heads/main";
        upstream.expect(requestTo(ref)).andRespond(request -> {
            String original = workflowService
                .scheduleHistory(project, "", "", "CHECKING", 1, 1)
                .items()
                .getFirst()
                .id();
            jdbcTemplate.update("UPDATE upstream_workflow_schedule_checks SET checked_at = 0 WHERE id = ?",
                original);
            assertThrows(UpstreamException.class, () ->
                workflowService.retrySchedule(project, original));
            return withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted("a".repeat(40)),
                MediaType.APPLICATION_JSON).createResponse(request);
        });
        upstream
            .expect(ExpectedCount.once(), requestTo(ref))
            .andRespond(withServerError());
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            workflowService.dispatchCalendarSchedules(flow.calendar().nextCheckAt());
            assertTrue(workflowService.recent(project).isEmpty());
            assertEquals(1,
                workflowService
                    .scheduleHistory(project, "", "", "RETRYING", 1, 5)
                    .total());
            UpstreamWorkflowDto.ScheduleCheck previous = workflowService
                .scheduleHistory(project, "", "", "RETRIED", 1, 5)
                .items()
                .getFirst();
            assertEquals("RETRYING", previous.retryOutcome());
            assertFalse(previous.retryable());
            assertFalse(workerPolicies
                    .warnings()
                    .stream()
                    .anyMatch(item ->
                            "SCHEDULE".equals(item.kind()) &&
                            "Interrupted fixture".equals(item.project())));
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
        }
    }

    @Test
    @Transactional
    void quotaRetriesStopAtPolicyLimitWithoutCreatingFailedBuilds() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Quota fixture","repository":"https://github.com/example/calendar",
                         "source":"BRANCH","refName":"main","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String path = projects + "/" + id + "/workflow";
        String graph = """
        {"scheduled":true,
         "calendar":{"frequency":"MONTHLY","hour":7,"minute":0,"monthDay":0,"zone":"UTC"},
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
            "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64));
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        String ref =
            "https://api.github.com/repos/example/calendar/git/ref/heads/main";
        upstream
            .expect(requestTo(ref))
            .andRespond(withTooManyRequests().header("Retry-After", "0"));
        upstream
            .expect(ExpectedCount.twice(), requestTo(ref))
            .andRespond(withServerError());
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph)).andExpect(status().isOk());
            long due = workflowService
                .configuration(id)
                .calendar()
                .nextCheckAt();
            workflowService.dispatchCalendarSchedules(due);
            for (int n = 1; n <= 2; n++) {
                UpstreamWorkflowDto.ScheduleCheck check = workflowService
                    .scheduleHistory(id, "", "", "RETRYING", 1, 5)
                    .items()
                    .getFirst();
                assertEquals(n, check.retryAttempt());
                assertTrue(check.retryAt() > due);
                workflowService.dispatchCalendarSchedules(check.retryAt());
            }
            assertEquals(1,
                workflowService
                    .scheduleHistory(id, "", "", "FAILED", 1, 5)
                    .total());
            assertEquals(2,
                workflowService
                    .scheduleHistory(id, "", "", "RETRIED", 1, 5)
                    .total());
            assertEquals(3,
                workflowService.scheduleHistory(id, "", "", "", 1, 5).total());
            assertEquals(0,
                workflowService
                    .scheduleHistory(id, "", "", "RETRYING", 1, 5)
                    .total());
            assertTrue(workerPolicies
                    .warnings()
                    .stream()
                    .anyMatch(item ->
                            "UPSTREAM_FAILED".equals(item.kind()) &&
                            "Quota fixture".equals(item.project())));
            assertTrue(workflowService.recent(id).isEmpty());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
        }
    }

    @Test
    void calendarScheduleChecksGitAndDeduplicatesTheSameVersion() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Calendar Git","repository":"https://github.com/example/calendar",
                         "source":"BRANCH","refName":"main","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String path = projects + "/" + id + "/workflow";
        String graph = """
        {"scheduled":true,
         "calendar":{"frequency":"MONTHLY","hour":7,"minute":0,"monthDay":0,"zone":"UTC"},
         "steps":[{"id":"step","kind":"SCRIPT","after":[],
            "script":{"image":"sha256:%s","workDirectory":".","command":"true"}}]}
        """.formatted("d".repeat(64));
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        upstream
            .expect(ExpectedCount.twice(),
                requestTo("https://api.github.com/repos/example/calendar/git/ref/heads/main"))
            .andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted("a".repeat(40)),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(ExpectedCount.once(),
                requestTo("https://api.github.com/repos/example/calendar/git/ref/heads/main"))
            .andRespond(withServerError());
        upstream
            .expect(requestTo("https://api.github.com/repos/example/calendar/git/ref/heads/main"))
            .andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted("b".repeat(40)),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo("https://api.github.com/repos/example/calendar/compare/" +
                        "a".repeat(40) +
                        "..." +
                        "b".repeat(40) +
                        "?per_page=1"))
            .andRespond(withSuccess("{\"status\":\"ahead\"}",
                    MediaType.APPLICATION_JSON));
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            mvc.perform(put(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.calendar.cron").value("0 0 7 L * *"));
            long due = workflowService
                .configuration(id)
                .calendar()
                .nextCheckAt();
            ZonedDateTime local = Instant.ofEpochMilli(due).atZone(ZoneId.of("UTC"));
            assertEquals(local.toLocalDate().lengthOfMonth(),
                local.getDayOfMonth());
            assertFalse(upstreamScheduleService.claim(id, due));
            workflowService.dispatchCalendarSchedules(due);
            workflowService.dispatchCalendarSchedules(due);
            assertEquals(1, workflowService.recent(id).size());
            workflowService.dispatchCalendarSchedules(workflowService.configuration(id).calendar().nextCheckAt());
            assertEquals(1, workflowService.recent(id).size());
            workflowService.dispatchCalendarSchedules(workflowService.configuration(id).calendar().nextCheckAt());
            MvcResult failed = mvc
                .perform(get(path + "/schedule-history")
                        .session(session)
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].outcome").value("FAILED"))
                .andExpect(jsonPath("$.data.items[0].runId").isEmpty())
                .andExpect(jsonPath("$.data.items[0].retryable").value(true))
                .andReturn();
            long checkedAt = JsonPath.read(failed.getResponse().getContentAsString(),
                "$.data.items[0].checkedAt");
            mvc.perform(get("/api/admin/upstream/projects/schedules/page")
                    .session(session)
                    .param("projectId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].entryId").value(""))
                .andExpect(jsonPath("$.data.items[0].lastAt").value(checkedAt));
            mvc.perform(get(path + "/schedule-history")
                    .session(session)
                    .param("outcome", "SKIPPED")
                    .param("keyword", "main"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].outcome").value("SKIPPED"));
            mvc.perform(get(path + "/schedule-history")
                    .session(session)
                    .param("outcome", "STARTED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].runId").value(workflowService.recent(id).getFirst().id()));
            String checkId = JsonPath.read(failed.getResponse().getContentAsString(),
                "$.data.items[0].id");
            String retryPath = path + "/schedule-history/" + checkId + "/retry";
            mvc.perform(authenticatedPost(retryPath, session, token)).andExpect(status().isOk());
            mvc.perform(authenticatedPost(retryPath, session, token)).andExpect(status().isConflict());
            mvc.perform(get(path + "/schedule-history")
                    .session(session)
                    .param("outcome", "RETRIED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].retryOutcome").value("STARTED"))
                .andExpect(jsonPath("$.data.items[0].id").value(checkId))
                .andExpect(jsonPath("$.data.items[0].retryable").value(false));
            assertEquals(2, workflowService.recent(id).size());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
            jdbcTemplate.update("DELETE FROM spk_platform_events WHERE category = 'UPSTREAM' AND subject_id = ?",
                id);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                id);
        }
    }

    @Test
    void schedulesWorkspaceAndRoutesBranchesFromValidatedTypedOutputs() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String image = "sha256:" + "4".repeat(64);
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Typed values and timer","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String workflow = projects + "/" + projectId + "/workflow";
        String graph = """
        {"scheduled":true,"intervalMinutes":7,"steps":[
        {"id":"sender","kind":"SCRIPT","after":[],"script":{"image":"%s","workDirectory":".","command":"true"},
            "values":{"inputs":[{"name":"base","type":"NUMBER","literal":2}],"outputs":[{"name":"total","type":"NUMBER"}]}},
        {"id":"enough","kind":"IF","after":["sender"],
            "decision":{"source":{"stepId":"sender","output":"total"},"comparison":"GE","expected":2}},
        {"id":"small","kind":"IF","after":["sender"],
            "decision":{"source":{"stepId":"sender","output":"total"},"comparison":"LE","expected":4}},
        {"id":"skip","kind":"SCRIPT","after":["enough"],"conditions":{"enough":"FALSE"},
            "script":{"image":"%s","workDirectory":".","command":"false"}},
        {"id":"receiver","kind":"SCRIPT","after":["sender","enough","small"],"conditions":{"enough":"TRUE","small":"FALSE"},
            "script":{"image":"%s","workDirectory":".","command":"true"},
            "values":{"inputs":[{"name":"count","type":"NUMBER","binding":{"stepId":"sender","output":"total"}}],"outputs":[]}}]}
        """.formatted(image, image, image);
        try {
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("\"expected\":4", "\"expected\":true")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("0030044"));
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("\"count\",\"type\":\"NUMBER\"",
                            "\"count\",\"type\":\"BOOLEAN\""))).andExpect(status().isBadRequest());
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.intervalMinutes").value(7));
            long now = System.currentTimeMillis();
            workflowService.dispatchWorkspaceSchedules(now);
            workflowService.dispatchWorkspaceSchedules(now + 60_000);
            assertEquals(1, workflowService.recent(projectId).size());
            String runId = workflowService.recent(projectId).getFirst().id();

            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            BuildClaimDto sender = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                "spk-worker");
            assertNotNull(sender);
            assertEquals(2,
                sender.scriptValues().inputs().get("base").intValue());
            List<String> trace = List.of("claimed:0",
                "prepare-workspace:1",
                "custom-stage-1:2",
                "report-script:3");
            MockMultipartFile invalid = new MockMultipartFile("valuesOutput",
                "{\"total\":\"five\"}".getBytes(StandardCharsets.UTF_8));
            assertThrows(BuildException.class, () ->
                buildTaskService.finish(sender.task().id(),
                    sender.leaseId(),
                    null,
                    null,
                    trace,
                    null,
                    null,
                    null,
                    null,
                    null,
                    true,
                    invalid));
            MockMultipartFile valid = new MockMultipartFile("valuesOutput",
                "{\"total\":5}".getBytes(StandardCharsets.UTF_8));
            buildTaskService.finish(sender.task().id(),
                sender.leaseId(),
                null,
                null,
                trace,
                null,
                null,
                null,
                null,
                null,
                true,
                valid);
            wakeWorkflow(runId, "sender");
            workflowService.executeNext();
            workflowService.executeNext();
            workflowService.executeNext();
            workflowService.executeNext();
            assertEquals("条件成立。",
                matrixNode(projectId, "enough").message());
            assertEquals("条件不成立。",
                matrixNode(projectId, "small").message());
            assertEquals("SKIPPED", matrixNode(projectId, "skip").state());
            prioritizeMatrixJobs(projectId);
            BuildClaimDto receiver = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                "spk-worker");
            assertNotNull(receiver);
            assertEquals(5,
                receiver.scriptValues().inputs().get("count").intValue());
            mvc.perform(get("/api/admin/builds/" + sender.task().id() + "/script-values").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5));
            workflowService.dispatchWorkspaceSchedules(now + 7 * 60_000);
            assertEquals(2, workflowService.recent(projectId).size());
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                projectId);
        }
    }

    @Test
    void passesAnIndependentScriptFileOnlyToTheClaimedConsumer() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String image = "sha256:" + "a".repeat(64);
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Standalone file pipeline","source":"WORKSPACE","repository":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String workflow = projects + "/" + projectId + "/workflow";
        String graph = """
        {"steps":[
        {"id":"writer","kind":"SCRIPT","after":[],"script":{"image":"%s","workDirectory":".","command":"true"},
            "files":{"output":true}},
        {"id":"reader","kind":"SCRIPT","after":["writer"],"script":{"image":"%s","workDirectory":".","command":"true"},
            "files":{"output":false,"inputs":[{"name":"version","stepId":"writer"}]}}]}
        """.formatted(image, image);
        try {
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace("\"name\":\"version\"",
                            "\"name\":\"../other\""))).andExpect(status().isBadRequest());
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph)).andExpect(status().isOk());
            String runId = workflowService.start(projectId).id();
            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            BuildClaimDto writer = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                true,
                "spk-worker");
            assertNotNull(writer);
            assertEquals("WORKSPACE", writer.task().source());
            assertTrue(writer.scriptFiles().output());
            byte[] bytes = "{\"version\":\"1.0\"}".getBytes(StandardCharsets.UTF_8);
            buildTaskService.finish(writer.task().id(),
                writer.leaseId(),
                null,
                null,
                List.of("claimed:0",
                    "prepare-workspace:1",
                    "custom-stage-1:2",
                    "report-script:3"),
                null,
                null,
                null,
                null,
                new MockMultipartFile("file",
                    "data.json",
                    "application/json",
                    bytes),
                true);
            wakeWorkflow(runId, "writer");
            workflowService.executeNext();
            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            BuildClaimDto reader = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                true,
                "spk-worker");
            assertNotNull(reader);
            assertEquals(List.of("version"), reader.scriptFiles().inputs());
            String input =
                "/api/worker/builds/" + reader.task().id() + "/script-input";
            String credential = "0123456789abcdef".repeat(4);
            mvc.perform(post(input)
                    .with(httpBasic("spk-worker", credential))
                    .param("leaseId", writer.leaseId())
                    .param("name", "version")).andExpect(status().isNotFound());
            mvc.perform(post(input)
                    .with(httpBasic("spk-worker", credential))
                    .param("leaseId", reader.leaseId())
                    .param("name", "version"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bytes").value(Base64.getEncoder().encodeToString(bytes)));
            mvc.perform(get("/api/admin/builds/" + writer.task().id() + "/script-output").session(session))
                .andExpect(status().isOk())
                .andExpect(content().bytes(bytes));
        } finally {
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                projectId);
        }
    }

    @Test
    void checksCodeWithoutExecutingItAndRejectsInvalidSavedScripts() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String route = "/api/admin/build/script-validation";
        for (String runtime : List.of("shell", "python", "npm")) {
            String invalid = switch (runtime) {
                case "shell" -> "if true; then";
                case "python" -> "def missing_colon()";
                default -> "npm run build";
            };
            ObjectNode request = objectMapper
                .createObjectNode()
                .put("runtime", runtime)
                .put("code", invalid);
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.line").isNumber());
        }
        Path absent = Files.createTempDirectory("spk-parser-test").resolve("executed");
        try {
            ObjectNode request = objectMapper
                .createObjectNode()
                .put("runtime", "python")
                .put("code",
                    "from pathlib import Path\nPath(" +
                        objectMapper.writeValueAsString(absent.toString()) +
                        ").touch()");
            mvc.perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(request.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true));
            assertFalse(Files.exists(absent));
        } finally {
            Files.deleteIfExists(absent);
            Files.delete(absent.getParent());
        }
        String template = """
        {"name":"无效脚本","script":{"image":"sha256:%s","workDirectory":".","runtime":"python","command":"def wrong()"}}
        """.formatted("b".repeat(64));
        mvc.perform(authenticatedPost("/api/admin/upstream/workflow-node-types",
                session,
                token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(template))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0040047"));
    }

    @Test
    void acceptsAuthenticatedWebhookOnceAndRunsOnlyTheMatchingScriptBranch() throws Exception {
        MockHttpSession session = login();
        Cookie csrf = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String image = "sha256:" + "c".repeat(64);
        MvcResult project = mvc
            .perform(authenticatedPost(projects, session, csrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Generic scripts","repository":"https://github.com/example/script-events",
                        "source":"BRANCH","refName":"main","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(project.getResponse().getContentAsString(),
            "$.data.id");
        String workflow = projects + "/" + projectId + "/workflow";
        String callback = "/api/public/workflows/" + projectId + "/runs";
        String graph = """
        {"scheduled":false,"steps":[
          {"kind":"SCRIPT","id":"start","after":[],"script":{"image":"%s","workDirectory":".","runtime":"python","command":"raise SystemExit(4)"}},
          {"kind":"SCRIPT","id":"success","after":["start"],"script":{"image":"%s","workDirectory":".","runtime":"npm","command":"build"}},
          {"kind":"SCRIPT","id":"recover","after":["start"],"conditions":{"start":"FAILED"},"script":{"image":"%s","workDirectory":".","command":"echo recovery"}}]}
        """.formatted(image, image, image);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
        upstream
            .expect(requestTo("https://api.github.com/repos/example/script-events/git/ref/heads/main"))
            .andRespond(withSuccess("""
                    {"object":{"type":"commit","sha":"%s"}}
                    """.formatted("f".repeat(40)),
                    MediaType.APPLICATION_JSON));
        Object original = ReflectionTestUtils.getField(github, "client");
        ReflectionTestUtils.setField(github, "client", builder.build());
        try {
            mvc.perform(put(workflow)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.steps[2].conditions.start").value("FAILED"));
            MvcResult issued = mvc
                .perform(authenticatedPost(workflow + "/webhook", session, csrf))
                .andExpect(status().isOk())
                .andReturn();
            String token = JsonPath.read(issued.getResponse().getContentAsString(),
                "$.data.token");
            mvc.perform(post(callback).header("Idempotency-Key", "delivery-1")).andExpect(status().isUnauthorized());
            mvc.perform(post(callback).header("Authorization", "Bearer " + token)).andExpect(status().isBadRequest());
            MvcResult accepted = mvc
                .perform(post(callback)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "delivery-1"))
                .andExpect(status().isAccepted())
                .andReturn();
            String runId = JsonPath.read(accepted.getResponse().getContentAsString(),
                "$.data.id");
            mvc.perform(post(callback)
                    .header("Authorization", "Bearer " + token)
                    .header("Idempotency-Key", "delivery-1"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.id").value(runId));
            assertEquals(1, workflowService.recent(projectId).size());
            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            BuildClaimDto first = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                "generic-worker");
            assertNotNull(first);
            assertTrue(first.script().command().contains("exec python3 - <<"));
            assertTrue(first.script().command().contains("raise SystemExit(4)"));
            buildTaskService.finish(first.task().id(),
                first.leaseId(),
                null,
                "custom-stage-1",
                List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
                null,
                null,
                null,
                null,
                null,
                false);
            wakeWorkflow(runId, "start");
            workflowService.executeNext();
            workflowService.executeNext();
            assertEquals("SKIPPED", matrixNode(projectId, "success").state());
            assertEquals("WAITING", matrixNode(projectId, "recover").state());
            prioritizeMatrixJobs(projectId);
            BuildClaimDto recovery = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                "generic-worker");
            assertNotNull(recovery);
            assertEquals("echo recovery", recovery.script().command());
            buildTaskService.finish(recovery.task().id(),
                recovery.leaseId(),
                null,
                null,
                List.of("claimed:0",
                    "fetch-source:1",
                    "custom-stage-1:2",
                    "report-script:3"),
                null,
                null,
                null,
                null,
                null,
                true);
            wakeWorkflow(runId, "recover");
            workflowService.executeNext();
            assertEquals("SUCCEEDED", matrixNode(projectId, "recover").state());
            assertEquals("FAILED",
                workflowService.recent(projectId).getFirst().state());
            mvc.perform(delete(workflow + "/webhook")
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isOk());
            mvc.perform(post(callback)
                    .header("Authorization", "Bearer " + token)
                    .header("Idempotency-Key", "delivery-2")).andExpect(status().isUnauthorized());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", original);
            jdbcTemplate.update("DELETE FROM spk_build_tasks WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id = ?",
                projectId);
        }
    }

    @Test
    void managesReusableWorkflowScriptNodes() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String route = "/api/admin/upstream/workflow-node-types";
        String draft = """
        {"name":"检查版本文件","script":{"image":"sha256:%s","workDirectory":".","command":"test -f VERSION"}}
        """.formatted("a".repeat(64));
        MvcResult created = mvc
            .perform(authenticatedPost(route, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.script.command").value("test -f VERSION"))
            .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        mvc.perform(get(route).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == '%s')].name".formatted(id)).value(contains("检查版本文件")));
        String contract = """
        {"inputs":[{"name":"commit","type":"STRING"},{"name":"flags","type":"JSON"},{"name":"attempts","type":"NUMBER"}],
         "outputs":[{"name":"passed","type":"BOOLEAN"}],"defaults":{"flags":null,"attempts":2},
         "fileInputs":["source-file"],"fileOutput":true}
        """;
        String withPorts = draft
            .strip()
            .replaceFirst("}$", ",\"contract\":" + contract + "}");
        mvc.perform(put(route + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(withPorts))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.contract.inputs[0].name").value("commit"))
            .andExpect(jsonPath("$.data.contract.defaults.commit").doesNotHaveJsonPath())
            .andExpect(jsonPath("$.data.contract.defaults.flags").hasJsonPath())
            .andExpect(jsonPath("$.data.contract.defaults.attempts").value(2))
            .andExpect(jsonPath("$.data.contract.outputs[0].type").value("BOOLEAN"))
            .andExpect(jsonPath("$.data.contract.fileInputs[0]").value("source-file"))
            .andExpect(jsonPath("$.data.contract.fileOutput").value(true));
        mvc.perform(put(route + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(withPorts.replace("\"attempts\":2", "\"attempts\":\"2\"")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errorCode").value("0030054"));
        mvc.perform(put(route + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft.replace("test -f VERSION", "test -s VERSION")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.script.command").value("test -s VERSION"))
            .andExpect(jsonPath("$.data.contract.fileInputs[0]").value("source-file"));
        mvc.perform(get(route).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == '%s')].contract.defaults.attempts".formatted(id)).value(contains(2)));
        mvc.perform(delete(route + "/" + id)
                .session(session)
                .cookie(token)
                .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isOk());
        mvc.perform(get(route).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.id == '%s')]".formatted(id)).isEmpty());
    }

    @Test
    void orchestratesVerifiedReleaseWithRetryAndManualApproval() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String projects = "/api/admin/upstream/projects";
        String artifactId = null;
        MvcResult created = mvc
            .perform(authenticatedPost(projects, session, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"name":"Workflow import fixture","repository":"https://github.com/example/workflow",
                         "source":"RELEASE","refName":"","fallbackBranch":""}
                        """))
            .andExpect(status().isOk())
            .andReturn();
        String projectId = JsonPath.read(created.getResponse().getContentAsString(),
            "$.data.id");
        String route = projects + "/" + projectId + "/workflow";
        byte[] bytes = spk("3.8-1", "workflow-fixture");
        String digest =
            "sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String commit = "e".repeat(40);
        String url =
            "https://github.com/example/workflow/releases/download/v3.8/workflow.spk";
        UpstreamCheckDto check = new UpstreamCheckDto(new UpstreamCandidateDto("RELEASE",
                "v3.8",
                commit,
                List.of(new UpstreamAssetDto("workflow.spk",
                        bytes.length,
                        digest,
                        url))),
            "FIRST",
            Instant.now().toString());
        Object original = ReflectionTestUtils.getField(assetImports,
            "downloader");
        Object messageSteps = ReflectionTestUtils.getField(ReflectionTestUtils.getField(workflowService, "flowEngine"),
            "flowMessaging");
        Object definitionSteps = ReflectionTestUtils.getField(workflowService,
            "flowDefinitions");
        Object normalNotifications = ReflectionTestUtils.getField(messageSteps,
            "notifications");
        Object normalPublicBase = ReflectionTestUtils.getField(messageSteps,
            "publicBase");
        List<ObjectNode> delivered = new ArrayList<>();
        WorkflowNotificationService delivery =
            new WorkflowNotificationService() {
                @Override
                public List<WorkflowNotificationConnectionDto> list() {
                    return List.of();
                }

                @Override
                public WorkflowNotificationConnectionDto save(String id,
                    WorkflowNotificationConnectionDto request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public WorkflowNotificationResult test(String id,
                    String recipient) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void validate(List<Notification> items) {}

                @Override
                public List<Notification> configuration(String id) {
                    return List.of();
                }

                @Override
                public void configure(String id, List<Notification> items) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void enqueue(String runId,
                    String eventType,
                    String eventKey,
                    List<Notification> items,
                    ObjectNode event) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<WorkflowNotificationDeliveryDto> history(String runId) {
                    return List.of();
                }

                @Override
                public void retry(String runId, String id, String recipient) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void deliverNext() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public boolean send(Notification item,
                    ObjectNode event,
                    String idempotencyKey) {
                    assertEquals("test-connection", item.target());
                    delivered.add(event);
                    return true;
                }
            };
        ReflectionTestUtils.setField(definitionSteps,
            "notifications",
            delivery);
        ReflectionTestUtils.setField(messageSteps, "notifications", delivery);
        ReflectionTestUtils.setField(messageSteps,
            "publicBase",
            "https://packages.example");
        int[] downloads = { 0 };
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    if (++downloads[0] == 1) throw new IOException("interrupted");
                    assertEquals(url, asset.downloadUrl());
                    Files.write(target,
                        downloads[0] == 2 ? new byte[] { 3 } : bytes);
                }
            });
        try {
            String draft = """
            {"scheduled":true,"steps":[
              {"id":"store","kind":"IMPORT_SPK","after":["compat","identity"]},
              {"id":"detect","kind":"DETECT","after":[]},
              {"id":"download","kind":"DOWNLOAD_SPK","value":".spk","after":["detect"]},
              {"id":"compat","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["download"]},
              {"id":"identity","name":"确认包标识","kind":"CHECK_PACKAGE","value":"workflow-fixture","after":["download"]},
              {"id":"review","kind":"APPROVAL","after":["store"],
               "settings":{"approval":{"mode":"MANUAL","approver":"admin"}}},
              {"id":"publish","kind":"PUBLISH","after":["review"],"conditions":{"review":"TRUE"}},
              {"id":"reminder","kind":"NOTIFY","after":["review"],"conditions":{"review":"WAITING_APPROVAL"},
               "settings":{"notifications":[{"target":"test-connection","text":"{{url}}"}]}}]}
            """;
            mvc.perform(put(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft.replace("[\"store\"]", "[\"publish\"]"))).andExpect(status().isBadRequest());
            MvcResult saved = mvc
                .perform(put(route)
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(draft))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.steps.length()").value(8))
                .andExpect(jsonPath("$.data.steps[3].name").value("确认包标识"))
                .andExpect(jsonPath("$.data.steps[4].id").value("store"))
                .andExpect(jsonPath("$.data.steps[4].after[1]").value("identity"))
                .andReturn();
            String revision = JsonPath.read(saved.getResponse().getContentAsString(),
                "$.data.revision");
            assertTrue(workflowService.enqueueScheduled(projectId, check));
            String layout = draft.replace("{\"id\":\"detect\"",
                "{\"position\":{\"x\":123,\"y\":245},\"id\":\"detect\"");
            mvc.perform(put(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(layout))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(revision));
            mvc.perform(get(route).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.steps[0].position.x").value(123))
                .andExpect(jsonPath("$.data.steps[0].position.y").value(245));
            assertTrue(workflowService.enqueueScheduled(projectId, check));
            assertEquals(1, workflowService.recent(projectId).size());
            mvc.perform(get(route + "/runs/page")
                    .session(session)
                    .param("trigger", "CRON")
                    .param("keyword", "v3.8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].trigger").value("CRON"))
                .andExpect(jsonPath("$.data.items[0].nodes").doesNotExist());
            mvc.perform(get(route + "/runs/page")
                    .session(session)
                    .param("trigger", "MANUAL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

            workflowService.executeNext();
            String runId = workflowService.recent(projectId).getFirst().id();
            mvc.perform(get(route + "/runs").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].nextStep").value(1))
                .andExpect(jsonPath("$.data[0].state").value("FAILED"));
            mvc.perform(authenticatedPost(route + "/runs/" + runId + "/retry",
                    session,
                    token)).andExpect(status().isOk());
            workflowService.executeNext();
            workflowService.executeNext();
            mvc.perform(get(route + "/runs").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].nextStep").value(2))
                .andExpect(jsonPath("$.data[0].state").value("FAILED"))
                .andExpect(jsonPath("$.data[0].artifactId").isEmpty());
            mvc.perform(authenticatedPost(route + "/runs/" + runId + "/retry",
                    session,
                    token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextStep").value(1));
            workflowService.executeNext();
            workflowService.executeNext();
            workflowService.executeNext();
            assertNull(workflowService.recent(projectId).getFirst().artifactId());
            workflowService.executeNext();
            artifactId = workflowService
                .recent(projectId)
                .getFirst()
                .artifactId();
            assertNotNull(artifactId);
            assertEquals("DRAFT",
                packageStore.find(artifactId, false).getState());
            workflowService.executeNext();
            assertEquals("DRAFT",
                packageStore.find(artifactId, false).getState());

            workflowService.executeNext();
            mvc.perform(get(route + "/runs").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].state").value("WAITING"));
            assertEquals(1, delivered.size());
            assertEquals("WAITING", delivered.getFirst().get("state").asText());
            assertEquals(artifactId,
                delivered.getFirst().get("artifact").asText());
            assertEquals("https://packages.example/?project=" +
                    projectId +
                    "&run=" +
                    runId +
                    "&node=review&approval=1#admin",
                delivered.getFirst().get("url").asText());
            mvc.perform(get("/api/account/workflow-approvals/" +
                        projectId +
                        "/" +
                        runId +
                        "/review").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifacts[0].id").value(artifactId))
                .andExpect(jsonPath("$.data.artifacts[0].packageId").value("workflow-fixture"))
                .andExpect(jsonPath("$.data.artifacts[0].sha256").value(digest.substring("sha256:".length())))
                .andExpect(jsonPath("$.data.artifacts[0].staticChecks[0].targetDsm").value("7.4-90080"))
                .andExpect(jsonPath("$.data.artifacts[0].staticChecks[0].state").value("SUCCEEDED"));
            mvc.perform(delete(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isConflict());
            mvc.perform(authenticatedPost(route + "/runs/" + runId + "/nodes/review/decision",
                    session,
                    token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"approved\":true,\"note\":\"经测试确认\"}")).andExpect(status().isOk());
            workflowService.executeNext();
            assertEquals("PUBLISHED",
                packageStore.find(artifactId, false).getState());
            assertEquals("SUCCEEDED",
                workflowService.recent(projectId).getFirst().state());
            assertEquals(3, downloads[0]);
            assertEquals(1, delivered.size());
            mvc.perform(delete(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())).andExpect(status().isOk());
            mvc.perform(get(route).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").isEmpty())
                .andExpect(jsonPath("$.data.scheduled").value(false));
            mvc.perform(get(route + "/runs/" + runId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.artifactId").value(artifactId));
            assertFalse(Files.exists(directory
                        .resolve("artifacts")
                        .resolve("workflow-staging")
                        .resolve(runId + ".spk")));
        } finally {
            ReflectionTestUtils.setField(definitionSteps,
                "notifications",
                normalNotifications);
            ReflectionTestUtils.setField(messageSteps,
                "notifications",
                normalNotifications);
            ReflectionTestUtils.setField(messageSteps,
                "publicBase",
                normalPublicBase);
            ReflectionTestUtils.setField(assetImports, "downloader", original);
            if (artifactId != null) {
                jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id=?",
                    artifactId);
                jdbcTemplate.update("DELETE FROM upstream_imports WHERE artifact_id=?",
                    artifactId);
                jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id=?",
                    artifactId);
                Files.deleteIfExists(directory.resolve("artifacts").resolve(artifactId + ".spk"));
            }
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id=?",
                projectId);
        }
    }

    @Test
    void runsIndependentArchitectureBranchesAndAnIsolatedScript() throws Exception {
        MockHttpSession session = login();
        Cookie token = csrfCookie();
        String repo = "https://github.com/example/dynamic-spk";
        String projects = "/api/admin/upstream/projects";
        String projectId = JsonPath.read(mvc
                .perform(authenticatedPost(projects, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"name":"Dynamic matrix fixture","repository":"https://github.com/example/dynamic-spk",
                             "source":"BRANCH","refName":"main"}
                            """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        String pipelines =
            "/api/admin/builds/projects/" + projectId + "/pipelines";
        List<String> artifacts = new ArrayList<>();
        try {
            String x86 = matrixRecipe(pipelines, "x86_64", session, token);
            String arm = matrixRecipe(pipelines, "armv8", session, token);
            String graph = """
            {"scheduled":true,"steps":[
              {"id":"detect","kind":"DETECT","after":[]},
              {"id":"script","kind":"SCRIPT","after":["detect"],"script":{
                "image":"sha256:%s","workDirectory":".","command":"test -f Makefile"}},
              {"id":"x","kind":"BUILD_SPK","value":"%s","after":["script"]},
              {"id":"vx","kind":"VERIFY_SPK","targetArchitecture":"x86_64","value":"7.4-90080","after":["x"]},
              {"id":"ax","kind":"APPROVAL","after":["vx"]},
              {"id":"px","kind":"PUBLISH","after":["ax"]},
              {"id":"a","kind":"BUILD_SPK","value":"%s","after":["script"]},
              {"id":"va","kind":"VERIFY_SPK","targetArchitecture":"armv8","value":"7.4-90080","after":["a"]},
              {"id":"aa","kind":"APPROVAL","after":["va"]},
              {"id":"pa","kind":"PUBLISH","after":["aa","ax"],"input":"aa"}]}
            """.formatted("a".repeat(64), x86, arm);
            String route = projects + "/" + projectId + "/workflow";
            mvc.perform(put(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph.replace(",\"input\":\"aa\"", ""))).andExpect(status().isBadRequest());
            mvc.perform(put(route)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(graph)).andExpect(status().isOk());
            UpstreamCheckDto check = new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH",
                    "main",
                    "c".repeat(40),
                    List.of()),
                "FIRST",
                Instant.now().toString(),
                repo,
                null);
            assertTrue(workflowService.enqueueScheduled(projectId, check));

            workflowService.executeNext();
            String runId = workflowService.recent(projectId).getFirst().id();
            prioritizeMatrixJobs(projectId);
            assertNull(buildTaskService.claim(true,
                    true,
                    9,
                    true,
                    true,
                    true,
                    true,
                    "matrix-worker"));
            BuildClaimDto script = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                "matrix-worker");
            assertNotNull(script);
            assertEquals("test -f Makefile", script.script().command());
            buildTaskService.finish(script.task().id(),
                script.leaseId(),
                null,
                null,
                List.of("claimed:0",
                    "fetch-source:1",
                    "custom-stage-1:2",
                    "report-script:3"),
                null,
                null,
                null,
                null,
                null,
                true);
            assertNull(buildTaskService
                    .progress(script.task().id())
                    .task()
                    .artifactId());
            wakeWorkflow(runId, "script");
            workflowService.executeNext();
            workflowService.executeNext();
            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            assertEquals(2,
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM spk_build_tasks WHERE project_id=? AND state='QUEUED'",
                    Integer.class,
                    projectId));
            jdbcTemplate.update("UPDATE spk_build_tasks SET queued_at=? WHERE pipeline_revision_id=?",
                Instant.now().minusSeconds(120).toString(),
                x86);
            BuildClaimDto x86Claim = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                "matrix-worker");
            assertNotNull(x86Claim);
            assertEquals(x86, x86Claim.pipeline().id());
            artifacts.add(finishMatrixPackage(x86Claim));
            BuildClaimDto armClaim = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                false,
                false,
                "matrix-worker",
                "linux/arm64");
            assertNotNull(armClaim);
            assertEquals(arm, armClaim.pipeline().id());
            assertNotEquals(x86Claim.task().id(), armClaim.task().id());
            buildTaskService.finish(armClaim.task().id(),
                armClaim.leaseId(),
                null,
                "build-spk",
                List.of("claimed:0", "fetch-source:1", "build-spk:2"),
                null,
                null,
                null,
                null,
                null);
            wakeWorkflow(runId, "x");
            wakeWorkflow(runId, "a");
            for (int index = 0; index < 4; index++) {
                workflowService.executeNext();
            }
            assertEquals("WAITING", matrixNode(projectId, "ax").state());
            assertEquals("FAILED", matrixNode(projectId, "a").state());
            assertEquals("PENDING", matrixNode(projectId, "va").state());
            workflowService.retry(projectId, runId, "a");
            workflowService.executeNext();
            prioritizeMatrixJobs(projectId);
            BuildClaimDto retry = buildTaskService.claim(true,
                true,
                9,
                true,
                true,
                true,
                true,
                true,
                false,
                false,
                "matrix-worker",
                "linux/arm64");
            assertEquals(armClaim.task().id(), retry.task().id());
            artifacts.add(finishMatrixPackage(retry));
            wakeWorkflow(runId, "a");
            for (int index = 0; index < 3; index++) {
                workflowService.executeNext();
            }
            assertEquals("WAITING", matrixNode(projectId, "aa").state());
            assertEquals(2, matrixNode(projectId, "a").attempts());
            assertEquals(1, matrixNode(projectId, "x").attempts());
            for (String artifact : artifacts) {
                packageStore.state(artifact, "APPROVED", "admin");
            }
            wakeWorkflow(runId, "ax");
            wakeWorkflow(runId, "aa");
            for (int index = 0; index < 4; index++) {
                workflowService.executeNext();
            }
            assertEquals("SUCCEEDED",
                workflowService.recent(projectId).getFirst().state());
            assertEquals(artifacts.get(0),
                matrixNode(projectId, "px").artifactId());
            assertEquals(artifacts.get(1),
                matrixNode(projectId, "pa").artifactId());
            for (String artifact : artifacts) {
                assertEquals("PUBLISHED",
                    packageStore.find(artifact, false).getState());
            }
        } finally {
            List<String> jobs = jdbcTemplate.queryForList("SELECT id FROM spk_build_tasks WHERE project_id=?",
                String.class,
                projectId);
            for (String job : jobs) {
                deleteQueuedLocalTask(job);
            }
            for (String artifact : artifacts) {
                jdbcTemplate.update("DELETE FROM spk_publication_events WHERE artifact_id=?",
                    artifact);
                jdbcTemplate.update("DELETE FROM spk_artifacts WHERE id=?",
                    artifact);
                Files.deleteIfExists(directory.resolve("artifacts").resolve(artifact + ".spk"));
            }
            jdbcTemplate.update("DELETE FROM spk_build_pipeline_revisions WHERE project_id=?",
                projectId);
            jdbcTemplate.update("DELETE FROM upstream_projects WHERE id=?",
                projectId);
        }
    }

    private void prioritizeMatrixJobs(String projectId) {
        jdbcTemplate.update("UPDATE spk_build_tasks SET queued_at=? WHERE project_id=? AND state='QUEUED'",
            Instant.now().minusSeconds(60).toString(),
            projectId);
    }

    private UpstreamWorkflowDto.NodeRun matrixNode(String projectId,
        String id) {
        return workflowService
            .recent(projectId)
            .getFirst()
            .nodes()
            .stream()
            .filter(node -> node.id().equals(id))
            .findFirst()
            .orElseThrow();
    }

    private void wakeWorkflow(String runId, String node) {
        jdbcTemplate.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json, ?, 0) WHERE run_id=?",
            "$.\"" + node + "\".readyAt",
            runId);
        jdbcTemplate.update("UPDATE upstream_workflow_runs SET available_at=0 WHERE id=?",
            runId);
    }

    private String matrixRecipe(String path,
        String arch,
        MockHttpSession session,
        Cookie token) throws Exception {
        ObjectNode body = objectMapper
            .createObjectNode()
            .put("template", "python")
            .put("image", "sha256:" + "a".repeat(64))
            .put("workDirectory", ".")
            .put("artifactPath", "dist")
            .put("serviceScript", "#!/bin/sh\nexit 0")
            .put("packageInfo",
                """
                package="dynamic-matrix-fixture"
                version="8.0-1"
                arch="%s"
                os_min_ver="7.0-40000"
                description="Dynamic matrix"
                """.formatted(arch));
        String revision = JsonPath.read(mvc
                .perform(authenticatedPost(path, session, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.toString()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(),
            "$.data.id");
        mvc.perform(authenticatedPost(path + "/" + revision + "/approve",
                session,
                token)).andExpect(status().isOk());
        return revision;
    }

    private String finishMatrixPackage(BuildClaimDto claim) throws Exception {
        byte[] bytes = spkWithInfo(claim.pipeline().packageInfo());
        return buildTaskService
            .finish(claim.task().id(),
                claim.leaseId(),
                null,
                null,
                List.of("claimed:0", "fetch-source:1", "upload-spk:2"),
                null,
                null,
                null,
                null,
                new MockMultipartFile("file",
                    "matrix.spk",
                    "application/octet-stream",
                    bytes))
            .artifactId();
    }

    private void importSavedAsset(String path,
        MockHttpSession session) throws Exception {
        byte[] bytes = spk("2.0-1");
        String digest =
            "sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String commit = "0123456789abcdef0123456789abcdef01234567";
        String api = "https://api.github.com/repos/SampleOwner/library-demo";
        String release = """
        {"tag_name":"v2","assets":[{"id":123,"name":"demo.spk","size":%d,"digest":"%s",
        "browser_download_url":"https://github.com/SampleOwner/library-demo/releases/download/v2/demo.spk"},
        {"name":"readme.zip","size":128,
        "browser_download_url":"https://github.com/SampleOwner/library-demo/releases/download/v2/readme.zip"}]}
        """.formatted(bytes.length, digest);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder)
            .ignoreExpectOrder(true)
            .build();
        upstream
            .expect(ExpectedCount.twice(), requestTo(api + "/releases/latest"))
            .andRespond(withSuccess(release, MediaType.APPLICATION_JSON));
        upstream
            .expect(ExpectedCount.twice(), requestTo(api + "/git/ref/tags/v2"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        commit +
                        "\"}}",
                    MediaType.APPLICATION_JSON));

        String replacement = "sha256:" + "d".repeat(64);
        upstream
            .expect(requestTo(api + "/releases/latest"))
            .andRespond(withSuccess(release.replace(digest, replacement),
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(api + "/git/ref/tags/v2")).andRespond(withSuccess("""
                {"object":{"type":"commit","sha":"%s"}}
                """.formatted(commit),
                MediaType.APPLICATION_JSON));

        Object originalClient = ReflectionTestUtils.getField(github, "client");
        Object originalDownloader = ReflectionTestUtils.getField(assetImports,
            "downloader");
        ReflectionTestUtils.setField(github, "client", builder.build());
        ReflectionTestUtils.setField(assetImports,
            "downloader",
            new GithubAssetDownloader() {
                @Override
                public void download(UpstreamAssetDto asset,
                    Path target) throws IOException {
                    Files.write(target, bytes);
                }
            });
        try {
            Cookie token = csrfCookie();
            String requestBody = """
            {"commitSha":"%s","name":"demo.spk","digest":"%s"}
            """.formatted(commit, digest);
            MvcResult response = mvc
                .perform(post(path)
                        .session(session)
                        .cookie(token)
                        .header("X-XSRF-TOKEN", token.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("2.0-1"))
                .andExpect(jsonPath("$.data.state").value("DRAFT"))
                .andReturn();
            String artifactId = JsonPath.read(response.getResponse().getContentAsString(),
                "$.data.id");
            String projectId = path.split("/")[5];
            jdbcTemplate.update("UPDATE upstream_observation_assets SET assets_json = json_remove(assets_json, '$[0].apiDownloadUrl') WHERE project_id = ?",
                projectId);
            jdbcTemplate.update("UPDATE spk_build_automation SET enabled = TRUE WHERE project_id = ?",
                projectId);
            mvc.perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(artifactId));
            UpstreamImportDo imported = upstreamImportMapper.selectOne(Wrappers.lambdaQuery(UpstreamImportDo.class).eq(UpstreamImportDo::getArtifactId,
                    artifactId));
            assertEquals("v2", imported.getReleaseTag());
            assertEquals(commit, imported.getCommitSha());
            assertEquals(digest.substring("sha256:".length()),
                imported.getSha256());
            assertEquals("https://github.com/SampleOwner/library-demo/releases/download/v2/demo.spk",
                imported.getDownloadUrl());
            assertEquals(1,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            String candidatePath = path.replaceFirst("/import$", "/candidate");
            mvc.perform(post(path)
                    .session(session)
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(requestBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0030009"));
            mvc.perform(get(candidatePath).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assets.length()").value(1))
                .andExpect(jsonPath("$.data.assets[0].name").value("demo.spk"))
                .andExpect(jsonPath("$.data.assets[0].digest").value(replacement));
            assertEquals(0,
                jdbcTemplate.queryForObject("SELECT enabled FROM spk_build_automation WHERE project_id = ?",
                    Integer.class,
                    projectId));
            mvc.perform(get("/api/admin/platform/events")
                    .session(session)
                    .param("category", "UPSTREAM")).andExpect(jsonPath("$.data[?(@.outcome == 'RELEASE_ASSETS_CHANGED')]").isNotEmpty());
            upstream.verify();
        } finally {
            ReflectionTestUtils.setField(github, "client", originalClient);
            ReflectionTestUtils.setField(assetImports,
                "downloader",
                originalDownloader);
        }
    }

    @Test
    void verifiesStoredDsmPresentationAndRecognizesRuntimeDeclarations() throws Exception {
        MockHttpSession session = login();
        String info = """
        package="DsmPresentationAcceptance"
        version="1.0-1"
        arch="geminilake"
        description="Movie library"
        description_chs="媒体库"
        maintainer="Upstream"
        maintainer_url="https://example.org/source"
        distributor="Packager"
        distributor_url="https://example.net/packages"
        install_dep_packages="ffmpeg8"
        adminprotocol="http"
        adminport="30056"
        adminurl="login"
        """;
        SpkArtifactDto nativePackage = packageStore.upload(new MockMultipartFile("file", spkWithInfo(info)));
        String path =
            "/api/admin/packages/" +
            nativePackage.getId() +
            "/dsm-presentation";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.description").value("Movie library"))
            .andExpect(jsonPath("$.data.chineseDescription").value("媒体库"))
            .andExpect(jsonPath("$.data.maintainer").value("Upstream"))
            .andExpect(jsonPath("$.data.maintainerUrl").value("https://example.org/source"))
            .andExpect(jsonPath("$.data.distributor").value("Packager"))
            .andExpect(jsonPath("$.data.distributorUrl").value("https://example.net/packages"))
            .andExpect(jsonPath("$.data.dependencies").value("ffmpeg8"))
            .andExpect(jsonPath("$.data.pkgDeps").doesNotExist())
            .andExpect(jsonPath("$.data.adminProtocol").value("http"))
            .andExpect(jsonPath("$.data.adminPort").value("30056"))
            .andExpect(jsonPath("$.data.adminUrl").value("login"))
            .andExpect(jsonPath("$.data.containerRuntimeDeclared").value(false));

        List<byte[]> containerPackages = List.of(spkWithInfo(info
                    .replace("1.0-1", "1.0-2")
                    .replace("ffmpeg8", "ContainerManager>=1432")),
            spkWithInfo(info.replace("1.0-1", "1.0-3"),
                "{\"docker-project\":{}}"),
            spkWithConfiguration(info.replace("1.0-1", "1.0-4"),
                Map.of("conf/PKG_DEPS", "[Docker]\nos_min_ver=7.0-40000\n"),
                packagePayload(false)));
        for (byte[] file : containerPackages) {
            SpkArtifactDto containerPackage = packageStore.upload(new MockMultipartFile("file", file));
            mvc.perform(get("/api/admin/packages/" +
                        containerPackage.getId() +
                        "/dsm-presentation").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.containerRuntimeDeclared").value(true));
        }

        String declaredDependencies = """
        [python314]
        os_min_ver=7.4-90080
        pkg_min_ver=3.14.10-6
        """;
        byte[] nativeWithDependencies = spkWithConfiguration(info.replace("1.0-1", "1.0-5"),
            Map.of("conf/PKG_DEPS", "\uFEFF" + declaredDependencies),
            packagePayload(false));
        SpkArtifactDto nativeWithDeps = packageStore.upload(new MockMultipartFile("file", nativeWithDependencies));
        mvc.perform(get("/api/admin/packages/" +
                    nativeWithDeps.getId() +
                    "/dsm-presentation").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.dependencies").value("ffmpeg8"))
            .andExpect(jsonPath("$.data.pkgDeps").value(declaredDependencies))
            .andExpect(jsonPath("$.data.containerRuntimeDeclared").value(false));

        Path stored = directory
            .resolve("artifacts")
            .resolve(nativePackage.getId() + ".spk");
        byte[] exact = Files.readAllBytes(stored);
        byte[] changed = exact.clone();
        changed[512] ^= 1;
        try {
            Files.write(stored, changed);
            mvc.perform(get(path).session(session))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("0010014"));
        } finally {
            Files.write(stored, exact);
        }
    }

    private MockHttpSession login() throws Exception {
        Cookie loginToken = csrfCookie();
        MockHttpSession session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(loginToken)
                    .header("X-XSRF-TOKEN", loginToken.getValue())
                    .param("username", "admin")
                    .param("password", "local-test-password"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        assertNotNull(session);
        return session;
    }

    private Cookie csrfCookie() throws Exception {
        Cookie cookie = mvc
            .perform(get("/api/public/csrf"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        return cookie;
    }

    private MockHttpServletRequestBuilder dsmQuery() {
        return get("/repository")
            .param("unique", "synology_geminilake_920+")
            .param("arch", "geminilake")
            .param("major", "7")
            .param("minor", "4")
            .param("build", "90080")
            .param("package_update_channel", "beta");
    }

    private void assertArtifactListMetadata(MockHttpSession session,
        String artifactId,
        String source) throws Exception {
        String row = "$.data[?(@.id == '" + artifactId + "')]";
        mvc.perform(get("/api/admin/packages").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath(row + ".sources[0]").value(contains(source)))
            .andExpect(jsonPath(row + ".maintainer").value(contains("SPK Platform")))
            .andExpect(jsonPath(row + ".description").value(contains("用于群晖验收")))
            .andExpect(jsonPath(row + ".created_at").isNotEmpty());
    }

    private byte[] spk(String version) throws IOException {
        return spk(version, "demo");
    }

    private byte[] spk(String version, String packageId) throws IOException {
        return spkWithInfo("""
            package="%s"
            version="%s"
            arch="geminilake"
            os_min_ver="7.0-40000"
            displayname="Acceptance"
            displayname_chs="验收套件"
            description="Install verification"
            description_chs="用于群晖验收"
            maintainer="SPK Platform"
            maintainer_url="https://example.org/original"
            distributor="Packager"
            distributor_url="https://spk.example/?package=demo"
            changelog="Updated <metadata>"
            qinst="yes"
            startable="no"
            """.formatted(packageId, version));
    }

    private byte[] rehearsedSpk(String info,
        String version) throws IOException {
        Map<String, String> scripts = new TreeMap<>();
        String command =
            "#!/bin/sh\n\"$here/sspks-upgrade\" demo " + version + " 1 ";
        scripts.put("scripts/preupgrade", command + "preupgrade\n");
        scripts.put("scripts/postupgrade", command + "postupgrade\n");
        scripts.put("scripts/start-stop-status", command + "check\n");
        scripts.put("scripts/sspks-original-start-stop-status",
            "#!/bin/sh\nexit 0\n");
        String helper = "scripts/sspks-upgrade";
        scripts.put(helper,
            "#!/usr/bin/env python3\n# 升级检查\n# SSPKS-ACCEPTANCE-V1 CLEANUP\n");
        StringBuilder manifest = new StringBuilder();
        scripts.forEach((name, body) ->
            manifest
                .append(name)
                .append(' ')
                .append(DigestUtils.sha256Hex(body))
                .append('\n'));
        scripts.put(helper,
            scripts.get(helper) +
                "# SSPKS-REHEARSAL-V1 " +
                DigestUtils.sha256Hex(manifest.toString()) +
                "\n");
        return spkWithConfiguration(info, scripts, packagePayload(false));
    }

    private byte[] spkWithInfo(String info) throws IOException {
        return spkWithInfo(info, null);
    }

    private byte[] spkWithInfo(String info,
        String resource) throws IOException {
        return spkWithPayload(info, resource, packagePayload(false));
    }

    private byte[] spkWithPayload(String info,
        String resource,
        byte[] payload) throws IOException {
        return spkWithConfiguration(info,
            resource == null ? Map.of() : Map.of("./conf/resource", resource),
            payload);
    }

    private byte[] spkWithConfiguration(String info,
        Map<String, String> configuration,
        byte[] payload) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "PACKAGE_ICON.PNG", ICON);
            entry(tar, "package.tgz", payload);
            for (Map.Entry<String, String> file : configuration.entrySet()) {
                entry(tar,
                    file.getKey(),
                    file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return output.toByteArray();
    }

    private byte[] packagePayload(boolean xz) throws IOException {
        return packagePayload(xz, "1.0-1");
    }

    private byte[] packagePayload(boolean xz,
        String version) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (OutputStream compressed = xz
                ? new XZCompressorOutputStream(output)
                : new GZIPOutputStream(output);
            TarArchiveOutputStream tar = new TarArchiveOutputStream(compressed)) {
            entry(tar,
                "VERSION",
                (version + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return output.toByteArray();
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        if (name.startsWith("scripts/")) entry.setMode(0755);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
