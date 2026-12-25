package com.morningtider.spk.source.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.component.SynologyDownloadCenter.Lookup;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 全程模拟目录和下载响应，禁止实际网络连接。 */
class SynologyDownloadCenterTest {

    private static final DsmTarget NAS = DsmTarget.DEFAULT;
    private static final String DSM = "7.4-90080";
    private static final String DOWNLOAD =
        "https://global.synologydownload.com/download/Package/spk/Tools.v2/2.5-14/Tools.v2-x86_64-2.5-14.spk?model=DS920%2B&bays=4&dsm_version=7.4.1&build_number=90080";
    private static final String CATALOG = """
    {"success":true,"info":{"productVer":"7.4",
    "system":{"detail":[{"items":[{"type":"DSM","rc":false,"cannot_download":false,"build_num":"90080","build_ver":"7.4.1"}]}]},
    "packages":{"detail":[{"items":[{"package":"Tools.v2","version":"2.5-14","tag":"","beta":false,
    "files":[{"url":"%s"}]}]}]}}}
    """.formatted(DOWNLOAD);
    private final Stub client = new Stub();
    private final SynologyDownloadCenter center = new SynologyDownloadCenter();

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(center, "client", client);
        ReflectionTestUtils.setField(center, "json", new ObjectMapper());
        ReflectionTestUtils.setField(center, "enabled", true);
    }

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void queriesOnlyPublicModelAndCachesCheckedDownloadsForExactReleaseTarget() {
        assertNull(center.lookup(NAS, DSM, false).find("Tools.v2").version());
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertNull(center.lookup(NAS, DSM, true).find("Tools.v2").version());
        TransactionSynchronizationManager.setActualTransactionActive(false);
        assertTrue(client.requests.isEmpty());
        Lookup lookup = center.lookup(NAS, DSM, true);
        assertNull(lookup.find("Another").version());
        assertNull(center.lookup(NAS, DSM, false).find("Tools.v2").version());
        assertEquals("2.5-14", lookup.find("Tools.v2").version());
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertEquals("2.5-14",
            center.lookup(NAS, DSM, true).find("Tools.v2").version());
        assertNull(center
                .lookup(DsmTarget.fromUnique("synology_geminilake_420+"),
                    DSM,
                    true)
                .find("Tools.v2")
                .version());
        assertNull(center.lookup(NAS, "7.4-90075", true).find("Tools.v2").version());
        assertEquals(List.of("GET https://www.synology.com/api/support/findDownloadInfo?lang=en-us&product=DS920%2B&major=7&minor=4",
                "HEAD " + DOWNLOAD),
            client.requests);
    }

    @Test
    void supportsArmWithoutInferringFromArchitectureAloneAndHonorsDisabledFlag() {
        assertNull(center
                .lookup(new DsmTarget(null, "armv8"), DSM, true)
                .find("Tools.v2")
                .version());
        ReflectionTestUtils.setField(center, "enabled", false);
        assertNull(center.lookup(NAS, DSM, true).find("Tools.v2").version());
        assertTrue(client.requests.isEmpty());
        ReflectionTestUtils.setField(center, "enabled", true);
        client.body = CATALOG.replace("DS920%2B", "DS223j").replace("x86_64",
            "armv8");
        assertEquals("2.5-14",
            center
                .lookup(DsmTarget.fromUnique("synology_rtd1619b_223j"),
                    DSM,
                    true)
                .find("Tools.v2")
                .version());
        assertTrue(client.requests.getFirst().contains("product=DS223j&"));
    }

    @Test
    void rejectsInconsistentOrUntrustedEntriesBeforeAnyHeadRequest() {
        for (String invalid : List.of(CATALOG.replace("7.4.1", "7.3.1"),
            CATALOG.replace("90080", "90081"),
            CATALOG.replace("DS920%2B", "DS420%2B"),
            CATALOG.replace("x86_64", "armv8"),
            CATALOG.replace("2.5-14.spk", "2.5-15.spk"),
            CATALOG.replace("https://", "http://"),
            CATALOG.replace(".com/download", ".com.evil.invalid/download"),
            CATALOG.replace(".com/download", ".com@other.invalid/download"),
            CATALOG.replace("beta\":false", "beta\":true"),
            CATALOG.replace(".spk?", ".spk?token=abc&"),
            CATALOG.replace("Tools.v2-x86", "Other-x86"))) {
            SynologyDownloadCenter isolated = new SynologyDownloadCenter();
            ReflectionTestUtils.setField(isolated, "client", client);
            ReflectionTestUtils.setField(isolated, "json", new ObjectMapper());
            ReflectionTestUtils.setField(isolated, "enabled", true);
            client.body = invalid;
            assertNull(isolated.lookup(NAS, DSM, true).find("Tools.v2").version());
        }
        assertTrue(client.requests.stream().allMatch(r -> r.startsWith("GET ")));
    }

    @Test
    void doesNotFollowRedirectsOrAcceptAnHtmlPageOrCacheFailedDownloads() {
        client.directoryStatus = 302;
        assertNotNull(center.lookup(NAS, DSM, true).find("Tools.v2").problem());
        client.directoryStatus = 200;
        client.downloadStatus = 302;
        assertNull(center.lookup(NAS, DSM, true).find("Tools.v2").version());
        client.downloadStatus = 200;
        client.media = "text/html";
        assertNull(center.lookup(NAS, DSM, true).find("Tools.v2").version());
        assertNull(center.lookup(NAS, DSM, false).find("Tools.v2").version());
        assertEquals(4, client.requests.size());
    }

    private static final class Stub extends ExternalCatalogClient {

        private String body = CATALOG;
        private int directoryStatus = 200;
        private int downloadStatus = 200;
        private String media = "application/octet-stream";
        private final List<String> requests = new ArrayList<>();

        @Override
        HttpURLConnection connect(URI uri,
            String mediaType) throws IOException {
            return new HttpURLConnection(uri.toURL()) {
                @Override
                public int getResponseCode() {
                    requests.add(getRequestMethod() + " " + url);
                    assertNull(getRequestProperty("Authorization"));
                    return getRequestMethod().equals("HEAD")
                        ? downloadStatus
                        : directoryStatus;
                }

                @Override
                public String getContentType() {
                    return media;
                }

                @Override
                public long getContentLengthLong() {
                    return 2048;
                }

                @Override
                public InputStream getInputStream() {
                    assertEquals("GET", getRequestMethod());
                    return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                }

                @Override
                public void disconnect() {}

                @Override
                public boolean usingProxy() {
                    return false;
                }

                @Override
                public void connect() {
                    throw new AssertionError("不允许真实请求");
                }
            };
        }
    }
}
