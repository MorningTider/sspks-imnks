package com.morningtider.spk.build.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.Mirror;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.RuntimePolicy;
import com.morningtider.spk.platform.dto.RuntimePolicy.Route;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.test.util.ReflectionTestUtils;

@Isolated
class BuildDependencyMirrorClientTest {

    @Test
    void acceptsDeploymentConfigurationAndRejectsOtherOriginsBeforeOpeningAConnection() {
        BuildDependencyMirrorClient client = configured("https://Mirror.example:443,https://cached.example:8443",
            "https://mirror.example=fixture-value",
            "http://proxy.example:3128");
        client.configure();
        assertEquals(List.of(new Mirror("https://mirror.example", true),
                new Mirror("https://cached.example:8443", false)),
            client.mirrors());
        assertTrue(client.usesProxy());
        for (String address : List.of("http://mirror.example/cache.tar.gz",
            "https://mirror.example:8443/cache.tar.gz",
            "https://cached.example/cache.tar.gz",
            "https://mirror.example.other.example/cache.tar.gz",
            "https://other@mirror.example/cache.tar.gz",
            "https://mirror.example/cache.tar.gz?token=fixture",
            "https://mirror.example/cache.tar.gz#fragment")) {
            BuildException failure = assertThrows(BuildException.class, () ->
                client.read(address, (stream, size) ->
                    fail("Untrusted destination was accepted")));
            assertEquals(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN.getCode(),
                failure.getErrorCode());
        }
    }

    @Test
    void requiresEachTokenToBelongToAnAllowedOriginAndRejectsProxyCredentialsInTheUrl() {
        BuildDependencyMirrorClient wrongMirror = configured("https://mirror.example",
            "https://elsewhere.example=fixture-value",
            "");
        assertThrows(IllegalArgumentException.class, wrongMirror::configure);
        BuildDependencyMirrorClient wrongProxy = configured("https://mirror.example",
            "",
            "http://user@proxy.example:3128");
        assertThrows(IllegalArgumentException.class, wrongProxy::configure);
    }

    @Test
    void usesOnlyApprovedDestinationsAndNeverSharesMappedCache() {
        BuildDependencyMirrorClient client = configured("https://mirror.example",
            "https://mirror.example=fixture-value",
            "");
        client.configure();
        for (String source : RuntimePolicy.PUBLIC_ORIGINS) {
            Route mapping = new Route("policy",
                source,
                "https://mirror.example",
                true);
            BuildDependencyMirrorClient batch = client.snapshot(routes(mapping));
            String path = "/packages/abc%2Fdef/file";
            assertEquals("https://mirror.example" + path,
                batch.destination(source + ":443" + path, true).toString());
            assertEquals(false, batch.isUnauthenticatedRegistry(source + path));
            assertTrue(client.isUnauthenticatedRegistry(source + path));
            assertThrows(BuildException.class, () ->
                batch.destination(source + path, false));
            assertThrows(BuildException.class, () ->
                client.validateRoutes(routes(mapping, mapping)));
            BuildDependencyMirrorClient disabled = client.snapshot(routes(new Route("off", source, source, false)));
            assertThrows(BuildException.class, () ->
                disabled.destination(source + path, true));
            assertEquals(false,
                disabled.isUnauthenticatedRegistry(source + path));
        }
    }

    @Test
    void refusesLocalAddressesAndHonorsDeploymentLocks() throws Exception {
        BuildDependencyMirrorClient client = configured("", "", "");
        client.configure();
        client.validateMirror("https://mirror.example");
        for (String invalid : List.of("https://localhost",
            "http://mirror.example",
            "https://127.0.0.1",
            "https://[::1]",
            "https://mirror.example/path",
            "https://mirror.example:8123",
            "https://registry.npmjs.org")) {
            assertThrows(BuildException.class, () ->
                client.validateMirror(invalid));
        }
        for (String local : List.of("::1",
            "169.254.169.254",
            "192.168.1.1",
            "10.0.0.1",
            "100.74.224.47",
            "127.0.0.1",
            "fd00::1")) {
            assertThrows(BuildException.class, () ->
                PublicMirrorSockets.requirePublic(java.net.InetAddress.getByName(local)));
        }
        BuildDependencyMirrorClient locked = configured("https://allowed.example",
            "",
            "");
        locked.configure();
        assertThrows(BuildException.class, () ->
            locked.validateMirror("https://other.example"));
        assertThrows(BuildException.class, () ->
            locked.probe("https://other.example"));
    }

    /** 用临时证书验证真正的 TLS 请求、路径、目标凭证及原始字节。 */
    @Test
    void lockedRegistryReadsFromConfiguredTlsServer(@TempDir Path temp) throws Exception {
        Path store = temp.resolve("test.p12");
        String password = "temporary-fixture";
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"),
                "bin",
                "keytool").toString(),
            "-genkeypair",
            "-alias",
            "test",
            "-keyalg",
            "EC",
            "-storetype",
            "PKCS12",
            "-keystore",
            store.toString(),
            "-storepass",
            password,
            "-dname",
            "CN=localhost",
            "-ext",
            "SAN=ip:127.0.0.1",
            "-validity",
            "1",
            "-noprompt").start();
        assertTrue(keytool.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, keytool.exitValue());
        KeyStore keys = KeyStore.getInstance(store.toFile(),
            password.toCharArray());
        KeyManagerFactory identity = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        identity.init(keys, password.toCharArray());
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(identity.getKeyManagers(), trust.getTrustManagers(), null);
        SSLSocketFactory previous =
            HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0),
            0);
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> observed = new AtomicReference<>();
        byte[] bytes = "dependency".getBytes(StandardCharsets.UTF_8);
        try {
            server.setHttpsConfigurator(new HttpsConfigurator(context));
            server.createContext("/", exchange -> {
                try (exchange) {
                    int request = requests.incrementAndGet();
                    String path = exchange.getRequestURI().getPath();
                    if (request == 1 || path.equals("/busy")) {
                        if (path.equals("/busy")) exchange
                            .getResponseHeaders()
                            .add("Retry-After", "120");
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    if (path.equals("/private")) {
                        exchange.sendResponseHeaders(403, -1);
                        return;
                    }
                    observed.set(exchange.getRequestURI().getRawPath() +
                            " " +
                            exchange
                                .getRequestHeaders()
                                .getFirst("Authorization"));
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
            HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory());
            String target =
                "https://127.0.0.1:" + server.getAddress().getPort();
            String source = "https://registry.npmjs.org";
            BuildDependencyMirrorClient client = configured(target + "," + source,
                target + "=destination," + source + "=unrelated",
                "");
            client.configure();
            BuildDependencyMirrorClient batch = client.snapshot(routes(new Route("tls", source, target, true)));
            byte[] received = batch.readRegistry(source + "/lib%2Fname/module.tgz",
                (stream, length) -> {
                    assertEquals(bytes.length, length.longValue());
                    try {
                        return stream.readAllBytes();
                    } catch (IOException e) {
                        return fail(e);
                    }
                });
            assertEquals("/lib%2Fname/module.tgz Bearer destination",
                observed.get());
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            assertTrue(MessageDigest.isEqual(digest.digest(bytes),
                    digest.digest(received)));
            assertEquals(2, requests.get());
            assertThrows(BuildException.class, () ->
                batch.readRegistry(source + "/busy", (input, size) -> fail()));
            assertThrows(BuildException.class, () ->
                batch.readRegistry(source + "/private", (input, size) -> fail()));
            assertThrows(IllegalStateException.class, () ->
                batch.readRegistry(source + "/invalid", (input, size) -> {
                    throw new IllegalStateException("checksum");
                }));
            assertEquals(5, requests.get());
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
            server.stop(0);
        }
    }

    private RuntimePolicy routes(Route... rules) {
        return new RuntimePolicy(null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            5,
            5,
            20,
            120,
            List.of(rules),
            null,
            null);
    }

    private BuildDependencyMirrorClient configured(String origins,
        String tokens,
        String proxy) {
        BuildDependencyMirrorClient client = new BuildDependencyMirrorClient();
        ReflectionTestUtils.setField(client, "allowedOrigins", origins);
        ReflectionTestUtils.setField(client, "tokenConfiguration", tokens);
        ReflectionTestUtils.setField(client, "proxyAddress", proxy);
        return client;
    }
}
