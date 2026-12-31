package com.morningtider.spk.backup;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.component.PublicationTargets;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.artifact.controller.SpkArtifactPublicController;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.artifact.service.impl.PackageStoreImpl;
import com.morningtider.spk.artifact.service.impl.SpkArtifactDoServiceImpl;
import com.morningtider.spk.artifact.service.impl.SpkSourceServiceImpl;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.auth.config.SecurityConfiguration;
import com.morningtider.spk.auth.controller.AuthController;
import com.morningtider.spk.auth.service.DatabaseAdminDetailsService;
import com.morningtider.spk.auth.service.impl.AccountAuditServiceImpl;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.platform.component.DeploymentOperations;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.platform.service.impl.PlatformSettingsServiceImpl;
import com.morningtider.spk.platform.service.impl.ResourceFetchServiceImpl;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.component.DsmDownloadRouting;
import com.morningtider.spk.repository.controller.DsmRepositoryController;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.service.impl.DsmRepositoryServiceImpl;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.service.impl.SpkSigningServiceImpl;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.service.ExternalFeedService;
import com.morningtider.spk.storage.component.StorageMonitor;
import com.morningtider.spk.upstream.service.GitCredentialService;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/**
 * 隔离恢复演练的独立入口。仅随演练工具分发，不打入生产服务。
 * 使用临时数据库、真实安全过滤器及 MVC 路由，不监听网络端口。
 */
public final class OfflineMvcDrill {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BASE = "https://repository.invalid";
    private static final int CHUNK = 4 * 1024 * 1024;

    private OfflineMvcDrill() {}

    /**
     * 只从标准输入读取演练请求，输出不含账号和文件详情的统计。
     *
     * @param args 无命令行参数
     * @throws Exception 认证、目录或下载未通过时终止演练
     */
    public static void main(String[] args) throws Exception {
        Request request = JSON.readValue(System.in, Request.class);
        require(Files.isRegularFile(Path.of("platform.db")) &&
                Files.isDirectory(Path.of("artifacts")));
        require(request.privateIds.matches("[A-Za-z0-9_., -]*"));
        DsmTarget device = DsmTarget.fromUnique(request.unique);
        require(device != null && request.firmware.matches("[0-9]+[.][0-9]+-[0-9]+"));
        Evidence result;
        try (AnnotationConfigWebApplicationContext context =
                new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("drill",
                        Map.of("platform.repository-base-url",
                            BASE,
                            "platform.storage",
                            "./artifacts",
                            "platform.admin-user",
                            "",
                            "platform.admin-password",
                            "",
                            "platform.archive-recovery-days",
                            request.recoveryDays,
                            "platform.private-package-ids",
                            request.privateIds)));
            context.register(DrillBeans.class);
            context.refresh();
            MockMvc client = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
            System.out.println("SSPKS_MVC_STAGE LOGIN");
            login(client, request);
            System.out.println("SSPKS_MVC_STAGE PUBLIC");
            List<SpkArtifactDto> published = context
                .getBean(PackageStore.class)
                .list(true);
            result = catalog(client,
                published,
                device,
                request.firmware,
                context.getBean(DsmArtifactIndex.class));
        }
        System.out.println("SSPKS_MVC_OK " + JSON.writeValueAsString(result));
    }

    private static void login(MockMvc client,
        Request request) throws Exception {
        require(client
                .perform(get("/api/admin/me"))
                .andReturn()
                .getResponse()
                .getStatus() == 401);
        MvcResult csrf = client.perform(get("/api/public/csrf")).andReturn();
        Cookie cookie = csrf.getResponse().getCookie("XSRF-TOKEN");
        JsonNode token = data(csrf);
        require(cookie != null &&
                cookie.getValue().equals(token.path("token").textValue()));
        MvcResult login = client
            .perform(post("/api/login")
                    .cookie(cookie)
                    .header(token.required("headerName").asText(),
                        cookie.getValue())
                    .param("username", request.admin)
                    .param("password", request.password))
            .andReturn();
        data(login);
        MockHttpSession session = (MockHttpSession) login
            .getRequest()
            .getSession(false);
        require(session != null);
        JsonNode account = data(client.perform(get("/api/admin/me").session(session)).andReturn());
        require(request.admin.equals(account.path("username").textValue()));
    }

    private static JsonNode data(MvcResult result) throws Exception {
        JsonNode body = response(result);
        require("0".equals(body.path("code").textValue()));
        return body.path("data");
    }

    private static JsonNode response(MvcResult result) throws Exception {
        require(result.getResponse().getStatus() == 200);
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static Evidence catalog(MockMvc client,
        List<SpkArtifactDto> published,
        DsmTarget device,
        String firmware,
        DsmArtifactIndex index) throws Exception {
        JsonNode web = data(client.perform(get("/api/public/packages")).andReturn());
        require(web.isArray() && web.size() == published.size());
        Map<String, SpkArtifactDto> links = new HashMap<>();
        for (SpkArtifactDto item : published) {
            Map<String, String> info = index
                .read(Path.of("artifacts", item.getId() + ".spk"),
                    item.getSha256())
                .info();
            require(item.getPackageId().equals(info.get("package")) &&
                    item.getVersion().equals(info.get("version")) &&
                    item.getArch().equals(info.get("arch")));
            links.put(BASE + "/downloads/" + item.getId() + ".spk", item);
        }
        Set<String> seen = new HashSet<>();
        for (JsonNode item : web) {
            String id = item.required("id").asText();
            SpkArtifactDto spk = links.get(BASE + "/downloads/" + id + ".spk");
            require(spk != null &&
                    seen.add(id) &&
                    spk
                        .getPackageId()
                        .equals(item.path("package_id").textValue()) &&
                    spk.getVersion().equals(item.path("version").textValue()) &&
                    spk.getSha256().equals(item.path("sha256").textValue()));
        }

        System.out.println("SSPKS_MVC_STAGE DSM");
        String[] version = firmware.split("[.-]");
        RequestBuilder query = post("/repository")
            .servletPath("/repository")
            .param("unique", device.unique())
            .param("arch", device.arch())
            .param("major", version[0])
            .param("minor", version[1])
            .param("build", version[2]);
        JsonNode packages = response(client.perform(query).andReturn()).path("packages");
        require(packages.isArray() && !packages.isEmpty());
        System.out.println("SSPKS_MVC_STAGE DOWNLOAD");
        Set<String> offered = new HashSet<>();
        long bytes = 0;
        for (JsonNode entry : packages) {
            String link = entry.required("link").asText();
            SpkArtifactDto spk = links.get(link);
            require(spk != null &&
                    offered.add(spk.getPackageId()) &&
                    spk
                        .getPackageId()
                        .equals(entry.path("package").textValue()) &&
                    spk
                        .getVersion()
                        .equals(entry.path("version").textValue()) &&
                    spk.getSizeBytes() == entry.path("size").asLong());
            // 链接必须命中本机型目录对应的本地已发布记录，任何 URL 都不交给网络客户端。
            download(client,
                link.substring(BASE.length()),
                spk,
                entry.required("md5").asText());
            bytes += spk.getSizeBytes();
        }
        return new Evidence(true, web.size(), offered.size(), bytes);
    }

    private static void download(MockMvc client,
        String path,
        SpkArtifactDto spk,
        String md5) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        MessageDigest dsmDigest = MessageDigest.getInstance("MD5");
        String tag = "\"" + spk.getSha256() + "\"";
        long size = spk.getSizeBytes();
        for (long begin = 0; begin < size; begin += CHUNK) {
            long end = Math.min(begin + CHUNK, size) - 1;
            String range = begin + "-" + end;
            MockHttpServletResponse response = client
                .perform(get(path)
                        .header(HttpHeaders.RANGE, "bytes=" + range)
                        .header(HttpHeaders.IF_RANGE, tag))
                .andReturn()
                .getResponse();
            require(response.getStatus() == 206 &&
                    tag.equals(response.getHeader(HttpHeaders.ETAG)) &&
                    ("bytes " + range + "/" + size).equals(response.getHeader(HttpHeaders.CONTENT_RANGE)));
            byte[] bytes = response.getContentAsByteArray();
            require(bytes.length == end - begin + 1);
            digest.update(bytes);
            dsmDigest.update(bytes);
        }
        require(HexFormat.of().formatHex(digest.digest()).equals(spk.getSha256()));
        require(HexFormat.of().formatHex(dsmDigest.digest()).equals(md5));
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("隔离恢复演练未通过");
    }

    private record Request(String admin,
        String password,
        String unique,
        String firmware,
        String privateIds,
        int recoveryDays) {}

    private record Evidence(boolean adminSessionVerified,
        int publicVersions,
        int dsmDownloads,
        long dsmBytes) {}

    /**
     * 显式装配待验证的控制器、数据库服务和安全链。无需启动主应用或扫描任务组件。
     */
    @EnableWebMvc
    @EnableWebSecurity
    @MapperScan({
        "com.morningtider.spk.auth.mapper",
        "com.morningtider.spk.build.mapper",
        "com.morningtider.spk.artifact.mapper",
        "com.morningtider.spk.channel.mapper",
        "com.morningtider.spk.device.mapper",
        "com.morningtider.spk.signing.mapper",
        "com.morningtider.spk.storage.mapper",
        "com.morningtider.spk.repository.mapper",
        "com.morningtider.spk.platform.mapper",
    })
    @Import({
        SecurityConfiguration.class,
        AuthController.class,
        DatabaseAdminDetailsService.class,
        AccountAuditServiceImpl.class,
        DsmRepositoryController.class,
        DsmRepositoryServiceImpl.class,
        SpkArtifactPublicController.class,
        PackageStoreImpl.class,
        PublicationTargets.class,
        SpkUpgradeRelease.class,
        UpgradeDeclarations.class,
        SpkArtifactDoServiceImpl.class,
        SigningKeys.class,
        SpkSigningServiceImpl.class,
        SpkSourceServiceImpl.class,
        PlatformSettingsServiceImpl.class,
        DeploymentOperations.class,
        DeploymentProxies.class,
        ResourceFetchServiceImpl.class,
        DsmArtifactIndex.class,
        FileDownloadResponse.class,
        MultipartProperties.class,
        BuildEnvironmentMonitor.class,
        StorageMonitor.class,
        DsmDownloadRouting.class,
    })
    static class DrillBeans {

        @Bean
        ObjectMapper json() {
            return JSON;
        }

        @Bean
        DataSource source() {
            return new DriverManagerDataSource("jdbc:sqlite:./platform.db");
        }

        @Bean
        JdbcTemplate jdbc(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        TransactionTemplate transactions(DataSource source) {
            return new TransactionTemplate(new DataSourceTransactionManager(source));
        }

        @Bean
        SqlSessionFactory sessions(DataSource source) throws Exception {
            MybatisSqlSessionFactoryBean factory =
                new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml"));
            return factory.getObject();
        }

        // 离线演练仅复核登录、目录与文件读取。禁止在备份上初始化或审批受信修订。
        @Bean
        TrustedBindingService trustedBindings() {
            return blocked(TrustedBindingService.class);
        }

        @Bean
        NetworkCatalogService networkCatalogs() {
            return blocked(NetworkCatalogService.class);
        }

        @Bean
        ExternalFeedService externalFeeds() {
            return blocked(ExternalFeedService.class);
        }

        @Bean
        PlatformEventService platformEvents() {
            return blocked(PlatformEventService.class);
        }

        @Bean
        PlatformWebhookService webhooks() {
            return blocked(PlatformWebhookService.class);
        }

        @Bean
        GitCredentialService gitCredentials() {
            return blocked(GitCredentialService.class);
        }

        @Bean
        DsmAcceptanceSourceService acceptance() {
            return blocked(DsmAcceptanceSourceService.class);
        }

        @Bean
        DeviceService deviceService() {
            return blocked(DeviceService.class);
        }

        private static <T> T blocked(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(),
                    new Class<?>[] { type },
                    (proxy, method, args) -> {
                        if (type == ExternalFeedService.class &&
                            method.getName().equals("resolve")) {
                            return new ExternalFeedResultDto(List.of(),
                                List.of());
                        }
                        throw new UnsupportedOperationException("离线演练禁用外部服务");
                    }));
        }
    }
}
