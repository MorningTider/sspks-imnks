package com.morningtider.spk.upstream.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowActionDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowActionDto.Method;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 使用部署方配置的连接执行流水线请求。请求地址和认证信息不下发给工作台。
 */
@Component
public class UpstreamWorkflowHttp {

    @Resource
    private PlatformSettingsService platformPolicy;

    private ServicePolicy options() {
        return platformPolicy == null
            ? ServicePolicy.defaults()
            : platformPolicy.automation().services();
    }

    private static final int MAX_BYTES = 64 * 1024;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();

    @Resource
    private ObjectMapper mapper;

    @Value("${platform.workflow.http-targets:}")
    private String configuration;

    private Map<String, Target> targets = Map.of();

    /** 装载指定的 HTTP 连接。 */
    @PostConstruct
    public void loadTargets() {
        if (configuration == null || configuration.isBlank()) return;
        try {
            Map<String, Target> saved = mapper.readValue(configuration,
                new TypeReference<Map<String, Target>>() {});
            saved.forEach((id, target) -> {
                if (!id.matches("[a-zA-Z0-9_-]{1,64}") ||
                    target == null ||
                    !validTarget(target)) {
                    throw invalid();
                }
            });
            targets = Map.copyOf(saved);
        } catch (JsonProcessingException | RuntimeException failure) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
        }
    }

    /** 返回工作台可选择的连接名称和路径能力。 */
    public List<Connection> connections() {
        Set<String> disabled = options().disabledHttp();
        return declared()
            .stream()
            .filter(c -> !disabled.contains(c.id()))
            .toList();
    }

    /** 列出允许的连接标识，不包含地址和凭据。 */
    public List<Connection> declared() {
        return targets
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry ->
                new Connection(entry.getKey(), entry.getValue().allowPath()))
            .toList();
    }

    /**
     * 检查请求配置，使用与实际发出请求相同的地址约束。
     *
     * @param action 节点中保存的请求配置
     * @param notification 是否为消息通知节点
     */
    public void validate(UpstreamWorkflowActionDto action,
        boolean notification) {
        if (action == null ||
            action.target() == null ||
            action.method() == null ||
            (notification && action.method() != Method.POST) ||
            (action.method() == Method.GET &&
                (action.input() != null || action.body() != null)) ||
            (action.input() != null && action.body() != null) ||
            (action.body() != null && json(action.body()).length > MAX_BYTES)) {
            throw invalid();
        }
        uri(action);
    }

    /**
     * 发出单次有界请求，返回状态及响应。
     *
     * @param action 请求配置
     * @param input 本次运行生成的请求正文
     * @param idempotencyKey 供外部服务去重的固定标识
     * @return HTTP 状态与解析后的响应
     */
    public Response send(UpstreamWorkflowActionDto action,
        JsonNode input,
        String idempotencyKey) {
        URI uri = uri(action);
        byte[] bytes = input == null ? null : json(input);
        if (bytes != null && bytes.length > MAX_BYTES) throw invalid();
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(options().httpSeconds()))
            .header("Accept", "application/json, text/plain, */*")
            .header("Idempotency-Key", idempotencyKey);
        String bearer = targets.get(action.target()).bearer();
        if (bearer != null && !bearer.isBlank()) request.header("Authorization",
            "Bearer " + bearer);
        if (bytes != null) request.header("Content-Type",
            "application/json; charset=utf-8");
        request.method(action.method().name(),
            bytes == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(bytes));
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request.build(),
            info -> new BoundedBody());
        try {
            HttpResponse<byte[]> response = pending.get(request.build().timeout().orElseThrow().toMillis(),
                TimeUnit.MILLISECONDS);
            JsonNode body = parse(response.body());
            return new Response(response.statusCode(),
                Map.of("status",
                    IntNode.valueOf(response.statusCode()),
                    "body",
                    body));
        } catch (InterruptedException failure) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw failed();
        } catch (ExecutionException | TimeoutException failure) {
            pending.cancel(true);
            throw failed();
        }
    }

    /** 只对已授权连接的固定地址发出 HEAD 探测，不接受临时 URL。 */
    public int probe(String id) {
        Target target = targets.get(id);
        if (target == null || options().disabledHttp().contains(id)) throw invalid();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(target.url()))
            .timeout(Duration.ofSeconds(options().httpSeconds()))
            .method("HEAD", HttpRequest.BodyPublishers.noBody());
        if (target.bearer() != null && !target.bearer().isBlank()) request.header("Authorization", "Bearer " + target.bearer());
        try {
            return client
                .send(request.build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (IOException e) {
            throw failed();
        }
    }

    private URI uri(UpstreamWorkflowActionDto action) {
        Target target = targets.get(action.target());
        if (target == null || options().disabledHttp().contains(action.target())) throw invalid();
        if (action.path() == null || action.path().isBlank()) return URI.create(target.url());
        if (!target.allowPath() || action.path().length() > 1024) throw invalid();
        try {
            URI base = URI.create(target.url());
            URI relative = URI.create(action.path());
            String path = relative.getRawPath();
            String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
            if (relative.isAbsolute() ||
                relative.getRawAuthority() != null ||
                relative.getRawFragment() != null ||
                path == null ||
                path.isBlank() ||
                path.startsWith("/") ||
                path.contains("\\") ||
                lower.contains("%2e") ||
                lower.contains("%2f") ||
                lower.contains("%5c") ||
                lower.contains("%25") ||
                !path.equals(relative.normalize().getRawPath())) {
                throw invalid();
            }
            URI destination = base.resolve(relative);
            if (!Objects.equals(destination.getRawAuthority(),
                    base.getRawAuthority()) ||
                !Objects.equals(destination.getScheme(), base.getScheme()) ||
                !destination.getRawPath().startsWith(base.getRawPath())) throw invalid();
            return destination;
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private boolean validTarget(Target target) {
        URI uri = URI.create(target.url());
        String token = target.bearer();
        return (("https".equals(uri.getScheme()) ||
                "http".equals(uri.getScheme())) &&
            uri.getHost() != null &&
            uri.getRawUserInfo() == null &&
            uri.getRawFragment() == null &&
            (!target.allowPath() ||
                (uri.getRawQuery() == null &&
                    uri.getRawPath().endsWith("/"))) &&
            (token == null ||
                (token.length() <= 4096 &&
                    token
                        .chars()
                        .allMatch(value -> value >= 33 && value <= 126))));
    }

    private byte[] json(JsonNode value) {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (JsonProcessingException failure) {
            throw invalid();
        }
    }

    private JsonNode parse(byte[] bytes) {
        if (bytes.length == 0) return NullNode.instance;
        try {
            JsonNode node = mapper
                .reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(bytes);
            return node == null || node.isMissingNode()
                ? NullNode.instance
                : node;
        } catch (IOException failure) {
            return TextNode.valueOf(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
    }

    private static UpstreamException failed() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_FAILED);
    }

    private record Target(String url, boolean allowPath, String bearer) {}

    /** 前端可选的连接。 */
    public record Connection(String id, boolean allowPath) {}

    /** HTTP 结果交给下游节点。 */
    public record Response(int status, Map<String, JsonNode> outputs) {}

    /** 读取有大小限制的外部响应。 */
    public static final class BoundedBody
        implements HttpResponse.BodySubscriber<byte[]>
    {

        private final CompletableFuture<byte[]> result =
            new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_BYTES - bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("Response exceeded limit"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable failure) {
            result.completeExceptionally(failure);
        }

        @Override
        public void onComplete() {
            result.complete(bytes.toByteArray());
        }
    }
}
