package com.morningtider.spk.gittransfer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 真实 Git HTTPS 协议测试，仓库、证书和服务都位于本机测试目录。
 */
class WorkflowFileTest {

    @TempDir
    Path root;

    @Test
    void readsExactCommitOverTlsButRejectsTagsLinksOversizeAndRedirects() throws Exception {
        Path repo = Files.createDirectories(root.resolve("upstream"));
        Path seed = Files.createDirectories(root.resolve("seed"));
        git(seed, "init", "--quiet", "--template=");
        Files.createDirectories(seed.resolve(".sspks"));
        String path = ".sspks/workflow.json";
        byte[] original = "{\"id\":\"original\"}".getBytes(StandardCharsets.UTF_8);
        Files.write(seed.resolve(path), original);
        Files.createSymbolicLink(seed.resolve("linked.json"), Path.of(path));
        git(seed, "add", ".");
        git(seed, "commit", "-qm", "first");
        String commit = git(seed, "rev-parse", "HEAD");
        git(seed, "tag", "-a", "v1", "-m", "annotated");
        String tag = git(seed, "rev-parse", "v1");
        Files.writeString(seed.resolve(path), "{\"id\":\"changed\"}");
        git(seed, "commit", "-qam", "second");
        git(repo, "clone", "--bare", "--quiet", seed.toString(), "project.git");
        git(repo.resolve("project.git"),
            "config",
            "uploadpack.allowFilter",
            "true");
        git(repo.resolve("project.git"),
            "config",
            "uploadpack.allowAnySHA1InWant",
            "true");
        SSLContext ssl = certificate();
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0),
            0);
        AtomicInteger authorized = new AtomicInteger();
        AtomicInteger redirected = new AtomicInteger();
        try {
            server.setHttpsConfigurator(new HttpsConfigurator(ssl));
            server.createContext("/upstream/project.git/", exchange ->
                serve(exchange, authorized));
            server.createContext("/upstream/redirect.git/", exchange -> {
                try (exchange) {
                    exchange
                        .getResponseHeaders()
                        .add("Location", "/forbidden/info/refs");
                    exchange.sendResponseHeaders(302, -1);
                }
            });
            server.createContext("/forbidden/", exchange -> {
                try (exchange) {
                    redirected.incrementAndGet();
                    exchange.sendResponseHeaders(403, -1);
                }
            });
            server.start();
            String origin =
                "https://127.0.0.1:" + server.getAddress().getPort();
            String repository = origin + "/upstream/project.git";
            HttpsGitVersionLookup reader = new HttpsGitVersionLookup();
            ReflectionTestUtils.setField(reader, "allowedOrigins", origin);
            ReflectionTestUtils.setField(reader,
                "caFile",
                root.resolve("ca.pem").toString());
            ReflectionTestUtils.setField(reader, "httpsProxy", "");
            GitRepositoryAccessDto login = new GitRepositoryAccessDto("fixture",
                "local-test");
            assertArrayEquals(original,
                reader.workflowFile(repository, commit, path, login, 1024));
            assertTrue(authorized.get() > 0);
            assertThrows(UpstreamException.class, () ->
                reader.workflowFile(repository, commit, path, login, 1));
            assertThrows(UpstreamException.class, () ->
                reader.workflowFile(repository,
                    commit,
                    "linked.json",
                    login,
                    1024));
            assertThrows(UpstreamException.class, () ->
                reader.workflowFile(repository, tag, path, login, 1024));
            assertThrows(UpstreamException.class, () ->
                reader.workflowFile(repository, commit, path, null, 1024));
            assertThrows(UpstreamException.class, () ->
                reader.workflowFile(origin + "/upstream/redirect.git",
                    commit,
                    path,
                    login,
                    1024));
            assertEquals(0, redirected.get());
            assertFalse(Files.exists(root.resolve(path)));
        } finally {
            server.stop(0);
        }
    }

    private SSLContext certificate() throws Exception {
        Path store = root.resolve("server.p12");
        String password = "test-fixture";
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"),
                "bin",
                "keytool").toString(),
            "-genkeypair",
            "-alias",
            "git",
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
        String pem = Base64.getMimeEncoder().encodeToString(keys.getCertificate("git").getEncoded());
        Files.writeString(root.resolve("ca.pem"),
            "-----BEGIN CERTIFICATE-----\n" +
                pem +
                "\n-----END CERTIFICATE-----\n");
        KeyManagerFactory identity = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        identity.init(keys, password.toCharArray());
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(identity.getKeyManagers(), null, null);
        return ssl;
    }

    private ProcessBuilder command(Path directory, String... args) {
        ProcessBuilder command = new ProcessBuilder("/usr/bin/git");
        command.command().addAll(Arrays.asList(args));
        command.directory(directory.toFile());
        Map<String, String> env = command.environment();
        env.clear();
        env.put("PATH", "/usr/bin:/bin");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_AUTHOR_NAME", "Fixture");
        env.put("GIT_AUTHOR_EMAIL", "git@example.invalid");
        env.put("GIT_COMMITTER_NAME", "Fixture");
        env.put("GIT_COMMITTER_EMAIL", "git@example.invalid");
        return command;
    }

    private String git(Path directory, String... args) throws Exception {
        Process process = command(directory, args)
            .redirectErrorStream(true)
            .start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS));
        String result = new String(process.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8).strip();
        assertEquals(0, process.exitValue(), result);
        return result;
    }

    private void serve(HttpExchange exchange,
        AtomicInteger authorized) throws IOException {
        try (exchange) {
            String auth =
                "Basic " +
                Base64.getEncoder().encodeToString("fixture:local-test".getBytes(StandardCharsets.UTF_8));
            if (!auth.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            authorized.incrementAndGet();
            ProcessBuilder command = command(root, "http-backend");
            byte[] payload = exchange.getRequestBody().readAllBytes();
            Map<String, String> env = command.environment();
            env.put("GIT_PROJECT_ROOT", root.toString());
            env.put("GIT_HTTP_EXPORT_ALL", "1");
            env.put("PATH_INFO", exchange.getRequestURI().getPath());
            env.put("REQUEST_METHOD", exchange.getRequestMethod());
            env.put("CONTENT_LENGTH", Integer.toString(payload.length));
            if (exchange.getRequestURI().getRawQuery() != null) env.put("QUERY_STRING",
                exchange.getRequestURI().getRawQuery());
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            if (type != null) env.put("CONTENT_TYPE", type);
            String protocol = exchange
                .getRequestHeaders()
                .getFirst("Git-Protocol");
            if (protocol != null) env.put("HTTP_GIT_PROTOCOL", protocol);
            Process backend = command.start();
            try {
                backend.getOutputStream().write(payload);
                backend.getOutputStream().close();
                byte[] raw = backend.getInputStream().readAllBytes();
                String text = new String(raw, StandardCharsets.ISO_8859_1);
                int split = text.indexOf("\r\n\r\n");
                if (split < 0) {
                    exchange.sendResponseHeaders(500, -1);
                    return;
                }
                int status = 200;
                for (String line : text.substring(0, split).split("\r\n")) {
                    String[] pair = line.split(": ", 2);
                    if (pair[0].equalsIgnoreCase("Status")) status =
                        Integer.parseInt(pair[1].substring(0, 3));
                    else exchange.getResponseHeaders().add(pair[0], pair[1]);
                }
                int offset = split + 4;
                exchange.sendResponseHeaders(status, raw.length - offset);
                exchange
                    .getResponseBody()
                    .write(raw, offset, raw.length - offset);
            } finally {
                if (backend.isAlive()) backend.destroyForcibly();
            }
        }
    }
}
