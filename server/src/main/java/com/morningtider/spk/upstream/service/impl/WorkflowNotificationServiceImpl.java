package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.service.PlatformWebhookChannelService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.BoundedBody;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto.Channel;
import com.morningtider.spk.upstream.entity.WorkflowNotificationConnectionDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.WorkflowNotificationConnectionMapper;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 通过经过授权的 Webhook、企业微信或微信推送连接发送消息。 */
@Service
public class WorkflowNotificationServiceImpl
    implements WorkflowNotificationService
{

    private static final String WECOM = "https://qyapi.weixin.qq.com/cgi-bin/";
    private static final String WXPUSHER =
        "https://wxpusher.zjiecode.com/api/send/message";
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    @Resource
    private WorkflowNotificationConnectionMapper connections;

    @Resource
    private PlatformWebhookChannelService webhooks;

    @Resource
    private ObjectMapper mapper;

    @Value("${SPK_WEBHOOK_MASTER_KEY:}")
    private String masterKey;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();

    @Override
    public List<WorkflowNotificationConnectionDto> list() {
        return connections
            .selectList(Wrappers.lambdaQuery(WorkflowNotificationConnectionDo.class).orderByAsc(WorkflowNotificationConnectionDo::getName))
            .stream()
            .map(WorkflowNotificationServiceImpl::view)
            .toList();
    }

    @Override
    @Transactional
    public WorkflowNotificationConnectionDto save(String id,
        WorkflowNotificationConnectionDto request) {
        if (request == null ||
            request.channel() == null ||
            request.name() == null ||
            request.name().isBlank() ||
            request.name().length() > 80 ||
            request.name().chars().anyMatch(Character::isISOControl)) throw invalid();
        WorkflowNotificationConnectionDo prior = id == null ? null : find(id);
        if (prior == null && connections.selectCount(null) >= 20) throw invalid();
        WorkflowNotificationConnectionDo row =
            new WorkflowNotificationConnectionDo();
        row.setId(prior == null ? UUID.randomUUID().toString() : id);
        row.setName(request.name().strip());
        row.setChannel(request.channel().name());
        if (request.channel() == Channel.WEBHOOK) {
            row.setAddress(webhooks.requireDestination(request.address()).toASCIIString());
        }
        if (request.channel() == Channel.WECOM_APP) {
            if (request.corporation() == null ||
                !request.corporation().matches("[a-zA-Z0-9_-]{1,64}") ||
                request.agentId() == null ||
                request.agentId() <= 0) throw invalid();
            row.setCorporation(request.corporation());
            row.setAgentId(request.agentId());
        }
        String secret = request.secret();
        if (secret != null && !secret.isBlank()) {
            if (!secret.matches("[!-~]{1,4096}")) throw invalid();
            row.setEncryptedSecret(encryptor().encrypt(secret));
        } else if (prior != null &&
            prior.getChannel().equals(row.getChannel()) &&
            Objects.equals(prior.getAddress(), row.getAddress()) &&
            Objects.equals(prior.getCorporation(), row.getCorporation()) &&
            Objects.equals(prior.getAgentId(), row.getAgentId())) {
            row.setEncryptedSecret(prior.getEncryptedSecret());
        }
        if (request.channel() != Channel.WEBHOOK &&
            row.getEncryptedSecret() == null) throw invalid();
        if (prior == null) {
            connections.insert(row);
        } else {
            connections.update(null,
                Wrappers.lambdaUpdate(WorkflowNotificationConnectionDo.class)
                    .eq(WorkflowNotificationConnectionDo::getId, id)
                    .set(WorkflowNotificationConnectionDo::getName,
                        row.getName())
                    .set(WorkflowNotificationConnectionDo::getChannel,
                        row.getChannel())
                    .set(WorkflowNotificationConnectionDo::getAddress,
                        row.getAddress())
                    .set(WorkflowNotificationConnectionDo::getCorporation,
                        row.getCorporation())
                    .set(WorkflowNotificationConnectionDo::getAgentId,
                        row.getAgentId())
                    .set(WorkflowNotificationConnectionDo::getEncryptedSecret,
                        row.getEncryptedSecret()));
        }
        return view(row);
    }

    @Override
    public void validate(List<Notification> items) {
        if (items.size() > 8) throw invalid();
        Set<String> destinations = new HashSet<>();
        for (Notification item : items) {
            Channel channel = Channel.valueOf(find(item.target()).getChannel());
            if (!destinations.add(item.target() + ":" + item.recipient()) ||
                item.text() == null ||
                item.text().isBlank() ||
                item.text().length() > 450 ||
                ((channel == Channel.WECOM_APP || channel == Channel.WECHAT) &&
                    (item.recipient() == null ||
                        !item.recipient().matches("[a-zA-Z0-9_.@|-]{1,200}")))) {
                throw invalid();
            }
        }
    }

    @Override
    public boolean send(Notification item, ObjectNode event, String key) {
        WorkflowNotificationConnectionDo connection = find(item.target());
        Channel channel = Channel.valueOf(connection.getChannel());
        String secret =
            connection.getEncryptedSecret() == null
                ? ""
                : encryptor().decrypt(connection.getEncryptedSecret());
        String text = item.text();
        for (String name : List.of("project",
            "version",
            "artifact",
            "state",
            "url")) {
            text = text.replace("{{" + name + "}}",
                event.path(name).asText(""));
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > 2048) return false;
        return switch (channel) {
            case WEBHOOK -> post(webhooks.requireDestination(connection.getAddress()),
                event.deepCopy().put("text", text),
                secret,
                key).accepted();
            case BOT -> weCom(post(URI.create(WECOM + "webhook/send?key=" + encode(secret)),
                    textBody(text),
                    "",
                    key));
            case WECOM_APP -> {
                Reply token = request(HttpRequest.newBuilder(URI.create(WECOM +
                                "gettoken?corpid=" +
                                encode(connection.getCorporation()) +
                                "&corpsecret=" +
                                encode(secret)))
                        .timeout(TIMEOUT)
                        .GET()
                        .build());
                if (!weCom(token) ||
                    !token.body().path("access_token").isTextual()) yield false;
                ObjectNode body = textBody(text)
                    .put("agentid", connection.getAgentId())
                    .put("touser", item.recipient())
                    .put("enable_duplicate_check", 1)
                    .put("duplicate_check_interval", 600);
                Reply sent = post(URI.create(WECOM +
                            "message/send?access_token=" +
                            encode(token.body().path("access_token").asText())),
                    body,
                    "",
                    key);
                yield weCom(sent) &&
                    sent.body().path("invaliduser").asText("").isBlank();
            }
            case WECHAT -> {
                ObjectNode body = mapper
                    .createObjectNode()
                    .put("appToken", secret)
                    .put("content", text)
                    .put("contentType", 1);
                body.putArray("uids").add(item.recipient());
                Reply reply = post(URI.create(WXPUSHER), body, "", key);
                yield reply.accepted() &&
                    reply.body().path("code").asInt(-1) == 1000;
            }
        };
    }

    private ObjectNode textBody(String text) {
        ObjectNode body = mapper.createObjectNode().put("msgtype", "text");
        body.putObject("text").put("content", text);
        return body;
    }

    private Reply post(URI address,
        ObjectNode body,
        String bearer,
        String key) {
        HttpRequest.Builder request = HttpRequest.newBuilder(address)
            .timeout(TIMEOUT)
            .header("Idempotency-Key", key)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (!bearer.isEmpty()) request.header("Authorization",
            "Bearer " + bearer);
        return request(request.build());
    }

    private Reply request(HttpRequest request) {
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request,
            response -> new BoundedBody());
        try {
            HttpResponse<byte[]> response = pending.get(TIMEOUT.toMillis(),
                TimeUnit.MILLISECONDS);
            JsonNode body;
            try {
                body = mapper.readTree(response.body());
            } catch (IOException malformed) {
                body = mapper.missingNode();
            }
            return new Reply(response.statusCode() >= 200 && response.statusCode() < 300,
                body == null ? mapper.missingNode() : body);
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            return new Reply(false, mapper.missingNode());
        } catch (ExecutionException | TimeoutException failed) {
            pending.cancel(true);
            return new Reply(false, mapper.missingNode());
        }
    }

    private boolean weCom(Reply reply) {
        return reply.accepted() && reply.body().path("errcode").asInt(-1) == 0;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) throw invalid();
        return Encryptors.delux(masterKey, "9307ae429c8012af");
    }

    private WorkflowNotificationConnectionDo find(String id) {
        WorkflowNotificationConnectionDo connection =
            id == null ? null : connections.selectById(id);
        if (connection == null) throw invalid();
        return connection;
    }

    private static WorkflowNotificationConnectionDto view(WorkflowNotificationConnectionDo row) {
        return new WorkflowNotificationConnectionDto(row.getId(),
            row.getName(),
            Channel.valueOf(row.getChannel()),
            row.getAddress(),
            row.getCorporation(),
            row.getAgentId(),
            row.getEncryptedSecret() != null,
            null);
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
    }

    private record Reply(boolean accepted, JsonNode body) {}
}
