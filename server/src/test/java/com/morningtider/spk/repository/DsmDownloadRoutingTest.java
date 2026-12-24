package com.morningtider.spk.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.repository.component.DsmDownloadRouting;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在相同目录请求中切换连接来源，验证公布地址、图标和断点续传。
 */
@SpringBootTest(properties = {
        "platform.admin-password=download-route-test",
        "platform.repository-base-url=https://repo.example/spk/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "SPK_LAN_BASE_URL=http://192.168.44.20:8090/",
        "SPK_LAN_CLIENT_CIDRS=192.168.44.0/24,fd00:1::/64,10.23.45.67/32",
        "SPK_DOWNLOAD_TRUSTED_PROXIES=127.0.0.1,::1,192.168.44.10",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class DsmDownloadRoutingTest {

    private static final String LAN = "http://192.168.44.20:8090/";
    private static final String PUBLIC = "https://repo.example/spk/";
    private static final URI CATALOG = URI.create("/repository?unique=synology_geminilake_920%2B&arch=geminilake&major=7&minor=2&build=69057");
    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path storage;

    @Resource
    private DsmDownloadRouting routing;

    @Resource
    private PackageStore packages;

    @Resource
    private MockMvc mvc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void selectsOneOriginForLinkIconAndRange() throws Exception {
        MockMultipartFile payload = file("1.0-1");
        SpkArtifactDto item = packages.upload(payload, "admin");
        packages.state(item.getId(), "APPROVED", "admin");
        packages.state(item.getId(), "PUBLISHED", "admin");
        String path = "downloads/" + item.getId();
        mvc.perform(get(CATALOG).with(request -> {
                request.setRemoteAddr("192.168.44.3");
                return request;
            }))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.packages[0].link").value(LAN + path + ".spk"))
            .andExpect(jsonPath("$.packages[0].thumbnail[0]").value(LAN + path + "/icon.png"));
        String response = mvc
            .perform(post(CATALOG)
                    .servletPath("/repository")
                    .header("X-Forwarded-For", "192.168.44.3")
                    .header("X-Forwarded-Host", "private.example")
                    .header("Host", "private.example")
                    .with(request -> {
                        request.setRemoteAddr("203.0.113.45");
                        return request;
                    }))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.packages[0].link").value(PUBLIC + path + ".spk"))
            .andExpect(jsonPath("$.packages[0].thumbnail[0]").value(PUBLIC + path + "/icon.png"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(response.contains("192.168."));
        assertFalse(response.contains("private.example"));
        mvc.perform(post(CATALOG)
                .servletPath("/repository")
                .header("X-Forwarded-For", "fd00:1::23")).andExpect(jsonPath("$.packages[0].link").value(LAN + path + ".spk"));
        mvc.perform(get("/" + path + "/icon.png")).andExpect(content().bytes(ICON));
        String etag = "\"" + item.getSha256() + "\"";
        mvc.perform(get("/" + path + ".spk")
                .header("Range", "bytes=0-63")
                .header("If-Range", etag))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("ETag", etag))
            .andExpect(content().bytes(Arrays.copyOf(payload.getBytes(), 64)));
    }

    @Test
    void onlyAcceptsOneAddressFromTrustedPeer() {
        assertEquals(LAN, route("10.23.45.67"));
        assertEquals(PUBLIC, route("10.23.45.68"));
        assertEquals(PUBLIC, route("192.168.44.10"));
        assertEquals(PUBLIC, route("192.168.44.10", "203.0.113.7"));
        assertEquals(PUBLIC,
            route("192.168.44.10", "192.168.44.13, 203.0.113.7"));
        assertEquals(PUBLIC, route("::1", "192.168.44.13", "203.0.113.7"));
        assertEquals(PUBLIC, route("127.0.0.1", "127.0.0.1"));
        assertEquals(PUBLIC, route("127.0.0.1", "example.org"));
        assertEquals(PUBLIC, route("127.0.0.1", "192.168.044.52"));
        assertEquals(PUBLIC, route("192.168.44.11", "192.168.44.19"));
        assertEquals(LAN, route("::1", "192.168.44.19"));
        assertEquals(LAN, route("fd00:1::7"));
        assertEquals(PUBLIC, route("fd00:2::7"));
    }

    private String route(String address, String... forwarded) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(address);
        for (String value : forwarded)
            request.addHeader("X-Forwarded-For", value);
        return routing.baseFor(request);
    }

    @Test
    void refusesAmbiguousOrUnsafeStartupConfiguration() {
        for (String cidr : List.of("",
            "0.0.0.0/0",
            "192.168.0.0/33",
            "192.168.1.123/24",
            "localhost/32",
            "::/0")) {
            assertThrows(ArtifactException.class, () ->
                configure(cidr, LAN, "none"));
        }
        for (String base : List.of("",
            "ftp://example.org",
            "https://user:secret@example.org",
            LAN + "?secret",
            LAN + "../bad")) {
            assertThrows(ArtifactException.class, () ->
                configure("192.168.1.0/24", base, "none"));
        }
        assertThrows(ArtifactException.class, () ->
            configure("192.168.1.0/24", LAN, "native"));
    }

    private void configure(String clients, String base, String strategy) {
        DsmDownloadRouting settings = new DsmDownloadRouting();
        ReflectionTestUtils.setField(settings, "publicBase", PUBLIC);
        ReflectionTestUtils.setField(settings, "lanBase", base);
        ReflectionTestUtils.setField(settings, "clients", clients);
        ReflectionTestUtils.setField(settings, "proxies", "");
        ReflectionTestUtils.setField(settings,
            "environment",
            new MockEnvironment().withProperty("server.forward-headers-strategy",
                strategy));
        settings.configure();
    }

    private MockMultipartFile file(String version) throws IOException {
        String info = """
        package="fixture"
        version="%s"
        arch="geminilake"
        os_min_ver="7.0-40000"
        """.formatted(version);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
            entry(tar, "PACKAGE_ICON.PNG", ICON);
        }
        return new MockMultipartFile("file", bytes.toByteArray());
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}
