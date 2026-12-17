package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.exception.PlatformWebhookErrorCode;
import com.morningtider.spk.platform.exception.PlatformWebhookException;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.PlatformWebhookChannelService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.BoundedBody;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto.Channel;
import com.morningtider.spk.upstream.dto.WorkflowNotificationDeliveryDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult.Code;
import com.morningtider.spk.upstream.entity.WorkflowNotificationConnectionDo;
import com.morningtider.spk.upstream.entity.WorkflowNotificationDeliveryDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.WorkflowNotificationConnectionMapper;
import com.morningtider.spk.upstream.mapper.WorkflowNotificationDeliveryMapper;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import jakarta.annotation.Resource;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 通过经过授权的 Webhook、企业微信或微信推送连接发送消息。 */
@Service
public class WorkflowNotificationServiceImpl
    implements WorkflowNotificationService
{

    @Resource
    private PlatformSettingsService platformPolicy;

    private ServicePolicy options() {
        return platformPolicy == null
            ? ServicePolicy.defaults()
            : platformPolicy.automation().services();
    }

    private static final String WECOM = "https://qyapi.weixin.qq.com/cgi-bin/";
    private static final String WXPUSHER =
        "https://wxpusher.zjiecode.com/api/send/message";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-zA-Z]+)}}");
    private static final Set<String> TEMPLATE_FIELDS = Set.of("project",
        "version",
        "artifact",
        "state",
        "url",
        "runId",
        "node",
        "message",
        "trigger",
        "approver",
        "entry",
        "time",
        "status");

    @Resource
    private WorkflowNotificationConnectionMapper connections;

    @Resource
    private PlatformWebhookChannelService webhooks;

    @Resource
    private WorkflowNotificationDeliveryMapper deliveries;

    @Resource
    private TransactionTemplate transactions;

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
            .map(this::view)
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
        Channel channel = request.channel();
        if (channel == Channel.WEBHOOK) {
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
        if (channel == Channel.EMAIL) {
            if (request.address() == null ||
                !request.address().matches("[a-zA-Z0-9.-]{1,253}") ||
                request.agentId() == null ||
                !Set.of(465, 587).contains(request.agentId()) ||
                !email(request.corporation())) throw invalid();
            requireSmtpHost(request.address());
            row.setAddress(request.address());
            row.setAgentId(request.agentId());
            row.setCorporation(request.corporation());
        }
        String recipient =
            request.recipient() == null ? "" : request.recipient().strip();
        if (!recipient.isEmpty() && !validRecipient(channel, recipient)) throw invalid();
        String secret = request.secret();
        if (secret != null && !secret.isBlank()) {
            if (!secret.matches("[!-~]{1,4096}")) throw invalid();
            requireSecret(channel, secret);
            if (channel == Channel.FEISHU &&
                request.signingSecret() != null &&
                !request.signingSecret().isBlank()) {
                if (!request.signingSecret().matches("[!-~]{1,200}")) throw invalid();
                secret += "\n" + request.signingSecret();
            }
            row.setEncryptedSecret(encryptor().encrypt(secret));
        } else if (prior != null &&
            prior.getChannel().equals(row.getChannel()) &&
            Objects.equals(prior.getAddress(), row.getAddress()) &&
            Objects.equals(prior.getCorporation(), row.getCorporation()) &&
            Objects.equals(prior.getAgentId(), row.getAgentId())) {
            row.setEncryptedSecret(prior.getEncryptedSecret());
            if (channel == Channel.FEISHU &&
                request.signingSecret() != null &&
                !request.signingSecret().isBlank()) {
                if (!request.signingSecret().matches("[!-~]{1,200}")) throw invalid();
                String url = encryptor()
                    .decrypt(prior.getEncryptedSecret())
                    .split("\n", 2)[0];
                row.setEncryptedSecret(encryptor().encrypt(url + "\n" + request.signingSecret()));
            }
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
        connections.saveRecipient(row.getId(),
            recipient.isEmpty() ? null : recipient);
        return view(row);
    }

    @Override
    public void validate(List<Notification> items) {
        if (items.size() > 8) throw invalid();
        Set<String> destinations = new HashSet<>();
        for (Notification item : items) {
            WorkflowNotificationConnectionDo connection = find(item.target());
            Channel channel = Channel.valueOf(connection.getChannel());
            String recipient = recipient(connection, item);
            if (!destinations.add(item.target() + ":" + recipient) ||
                item.text() == null ||
                item.text().isBlank() ||
                item.text().length() > 450 ||
                !validRecipient(channel, recipient)) throw invalid();
        }
    }

    private String recipient(WorkflowNotificationConnectionDo connection,
        Notification item) {
        if (item.recipient() != null && !item.recipient().isBlank()) return item
            .recipient()
            .strip();
        return Objects.toString(connections.recipient(connection.getId()), "");
    }

    private static boolean validRecipient(Channel channel, String recipient) {
        return switch (channel) {
            case EMAIL -> email(recipient);
            case TELEGRAM -> recipient.matches("-?[0-9]{1,20}|@[a-zA-Z0-9_]{4,32}");
            case WECOM_APP, WECHAT -> recipient.matches("[a-zA-Z0-9_.@|-]{1,200}");
            default -> recipient.isEmpty();
        };
    }

    private static boolean email(String address) {
        return (address != null &&
            address.length() <= 200 &&
            address.matches("[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9.-]+"));
    }

    private void requireSecret(Channel channel, String secret) {
        switch (channel) {
            case FEISHU -> {
                if (!secret.matches("https://open\\.feishu\\.cn/open-apis/bot/v2/hook/[a-zA-Z0-9-]+")) throw invalid();
            }
            case SYNOLOGY_CHAT -> synologyDestination(secret);
            case TELEGRAM -> {
                if (!secret.matches("[0-9]{5,20}:[A-Za-z0-9_-]{15,150}")) throw invalid();
            }
            case IYUU -> {
                if (!secret.matches("IYUU[a-zA-Z0-9]{6,128}")) throw invalid();
            }
            default -> {
            }
        }
    }

    private URI synologyDestination(String address) {
        try {
            URI uri = URI.create(address);
            if (!"https".equals(uri.getScheme()) ||
                uri.getHost() == null ||
                uri.getUserInfo() != null ||
                uri.getFragment() != null ||
                (uri.getPort() != -1 && uri.getPort() != 443)) throw invalid();
            webhooks.requireDestination("https://" + uri.getHost());
            return uri;
        } catch (IllegalArgumentException invalidUri) {
            throw invalid();
        }
    }

    private static String render(String template, ObjectNode event) {
        return PLACEHOLDER.matcher(template).replaceAll(match ->
            TEMPLATE_FIELDS.contains(match.group(1))
                ? Matcher.quoteReplacement(event.path(match.group(1)).asText(""))
                : Matcher.quoteReplacement(match.group()));
    }

    @Override
    public boolean send(Notification item, ObjectNode event, String key) {
        return sendWithResult(item, event, key) == Code.ACCEPTED;
    }

    @Override
    public WorkflowNotificationResult test(String id, String recipient) {
        find(id);
        ObjectNode event = mapper
            .createObjectNode()
            .put("project", "通知配置测试")
            .put("eventType", "TEST")
            .put("status", "测试通知");
        return WorkflowNotificationResult.from(sendWithResult(new Notification(id, recipient, "这是一条套件工作台测试通知。"),
                event,
                UUID.randomUUID().toString()));
    }

    @Override
    public Code sendWithResult(Notification item,
        ObjectNode event,
        String key) {
        try {
            return deliver(item, event, key);
        } catch (UpstreamException failure) {
            return UpstreamErrorCode.WORKFLOW_SMTP_HOST_DENIED.getCode().equals(failure.getErrorCode())
                ? Code.HOST_NOT_ALLOWED
                : Code.CONFIGURATION_ERROR;
        } catch (PlatformWebhookException failure) {
            return PlatformWebhookErrorCode.CHANNEL_HOST_DENIED.getCode().equals(failure.getErrorCode())
                ? Code.HOST_NOT_ALLOWED
                : Code.CONFIGURATION_ERROR;
        } catch (RuntimeException failure) {
            return Code.CONFIGURATION_ERROR;
        }
    }

    private Code deliver(Notification item, ObjectNode event, String key) {
        WorkflowNotificationConnectionDo connection = find(item.target());
        Channel channel = Channel.valueOf(connection.getChannel());
        String secret =
            connection.getEncryptedSecret() == null
                ? ""
                : encryptor().decrypt(connection.getEncryptedSecret());
        String text = render(item.text(), event);
        String approvalUrl = event.path("url").asText("");
        if ("WAITING_APPROVAL".equals(event.path("eventType").asText()) &&
            !approvalUrl.isBlank() &&
            !text.contains(approvalUrl)) {
            text += "\n" + approvalUrl;
        }
        String recipient = recipient(connection, item);
        if (!validRecipient(channel, recipient)) return Code.INVALID_RECIPIENT;
        if (text.getBytes(StandardCharsets.UTF_8).length > 2048) return Code.MESSAGE_TOO_LARGE;
        return switch (channel) {
            case WEBHOOK -> post(webhooks.requireDestination(connection.getAddress()),
                event.deepCopy().put("text", text),
                secret,
                key).result();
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
                        .timeout(Duration.ofSeconds(options().webhookSeconds()))
                        .GET()
                        .build());
                if (token.result() != Code.ACCEPTED) yield token.result();
                if (!token.body().path("access_token").isTextual()) yield Code.AUTH_FAILED;
                ObjectNode body = textBody(text)
                    .put("agentid", connection.getAgentId())
                    .put("touser", recipient)
                    .put("enable_duplicate_check", 1)
                    .put("duplicate_check_interval", 600);
                Reply sent = post(URI.create(WECOM +
                            "message/send?access_token=" +
                            encode(token.body().path("access_token").asText())),
                    body,
                    "",
                    key);
                if (!sent.body().path("invaliduser").asText("").isBlank()) yield Code.INVALID_RECIPIENT;
                yield weCom(sent);
            }
            case EMAIL -> email(connection, secret, recipient, event, text);
            case FEISHU -> feishu(secret, text, key);
            case SYNOLOGY_CHAT -> {
                Reply reply = post(synologyDestination(secret),
                    mapper.createObjectNode().put("text", text),
                    "",
                    key);
                yield deliveryResult(reply,
                    reply.body().path("success").asBoolean(false));
            }
            case TELEGRAM -> {
                Reply reply = post(URI.create("https://api.telegram.org/bot" + secret + "/sendMessage"),
                    mapper
                        .createObjectNode()
                        .put("chat_id", recipient)
                        .put("text", text),
                    "",
                    key);
                yield deliveryResult(reply,
                    reply.body().path("ok").asBoolean(false));
            }
            case IYUU -> {
                Reply reply = post(URI.create("https://iyuu.cn/" + secret + ".send"),
                    mapper
                        .createObjectNode()
                        .put("text", "流水线通知")
                        .put("desp", text),
                    "",
                    key);
                yield deliveryResult(reply,
                    reply.body().path("errcode").asInt(-1) == 0);
            }
            case WECHAT -> {
                ObjectNode body = mapper
                    .createObjectNode()
                    .put("appToken", secret)
                    .put("content", text)
                    .put("contentType", 1);
                body.putArray("uids").add(recipient);
                Reply reply = post(URI.create(WXPUSHER), body, "", key);
                yield deliveryResult(reply,
                    reply.body().path("code").asInt(-1) == 1000);
            }
        };
    }

    private Code feishu(String credential, String text, String key) {
        String[] parts = credential.split("\n", 2);
        ObjectNode body = mapper.createObjectNode().put("msg_type", "text");
        body.putObject("content").put("text", text);
        if (parts.length == 2) {
            String timestamp = Long.toString(Instant.now().getEpochSecond());
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec((timestamp + "\n" + parts[1]).getBytes(StandardCharsets.UTF_8),
                        "HmacSHA256"));
                body.put("timestamp", timestamp).put("sign",
                    Base64.getEncoder().encodeToString(mac.doFinal()));
            } catch (NoSuchAlgorithmException | InvalidKeyException failure) {
                return Code.CONFIGURATION_ERROR;
            }
        }
        Reply reply = post(URI.create(parts[0]), body, "", key);
        return deliveryResult(reply,
            reply
                .body()
                .path("code")
                .asInt(reply.body().path("StatusCode").asInt(-1)) == 0);
    }

    private void requireSmtpHost(String address) {
        try {
            webhooks.requireDestination("https://" + address);
        } catch (PlatformWebhookException failure) {
            if (PlatformWebhookErrorCode.CHANNEL_HOST_DENIED.getCode().equals(failure.getErrorCode())) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SMTP_HOST_DENIED,
                    failure);
            }
            throw failure;
        }
    }

    private Code email(WorkflowNotificationConnectionDo connection,
        String password,
        String recipient,
        ObjectNode event,
        String text) {
        requireSmtpHost(connection.getAddress());
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(connection.getAddress());
        sender.setPort(connection.getAgentId());
        sender.setUsername(connection.getCorporation());
        sender.setPassword(password);
        Properties properties = sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        if (sender.getPort() == 465) properties.setProperty("mail.smtp.ssl.enable",
            "true");
        else {
            properties.setProperty("mail.smtp.starttls.enable", "true");
            properties.setProperty("mail.smtp.starttls.required", "true");
        }
        ServicePolicy limits = options();
        properties.setProperty("mail.smtp.connectiontimeout",
            Integer.toString(limits.smtpConnect() * 1000));
        properties.setProperty("mail.smtp.timeout",
            Integer.toString(limits.smtpIo() * 1000));
        properties.setProperty("mail.smtp.writetimeout",
            Integer.toString(limits.smtpIo() * 1000));
        try {
            MimeMessageHelper message = new MimeMessageHelper(sender.createMimeMessage(),
                StandardCharsets.UTF_8.name());
            message.setFrom(connection.getCorporation());
            message.setTo(recipient);
            message.setSubject("流水线通知 · " +
                    event.path("project").asText("").replaceAll("[\\r\\n]", " "));
            message.setText(text);
            sender.send(message.getMimeMessage());
            return Code.ACCEPTED;
        } catch (MailException | MessagingException failure) {
            Code result = transportFailure(failure);
            return result == Code.DELIVERY_FAILED ? Code.REJECTED : result;
        }
    }

    @Override
    public List<Notification> configuration(String projectId) {
        String json = deliveries.configuration(projectId);
        return json == null
            ? List.of()
            : decode(json, new TypeReference<List<Notification>>() {});
    }

    @Override
    public void configure(String projectId, List<Notification> items) {
        validate(items);
        deliveries.saveConfiguration(projectId, encodeJson(items));
    }

    @Override
    public void enqueue(String runId,
        String eventType,
        String eventKey,
        List<Notification> items,
        ObjectNode event) {
        for (int index = 0; index < items.size(); index++) {
            Notification item = items.get(index);
            WorkflowNotificationConnectionDo connection =
                connections.selectById(item.target());
            Notification delivery =
                connection == null
                    ? item
                    : new Notification(item.target(),
                          recipient(connection, item),
                          item.text());
            WorkflowNotificationDeliveryDo row =
                new WorkflowNotificationDeliveryDo();
            row.setId(UUID.nameUUIDFromBytes((runId + "\n" + eventKey + "\n" + index).getBytes(StandardCharsets.UTF_8)).toString());
            row.setRunId(runId);
            row.setEventType(eventType);
            row.setConnection(connection == null ? "连接不可用" : connection.getName());
            row.setPayload(encodeJson(new QueuedMessage(delivery, event)));
            row.setAvailableAt(System.currentTimeMillis());
            if (deliveries.enqueue(row) == 1) deliveries.allowRetry(row.getId(),
                options().maxDeliveries());
        }
    }

    @Override
    public List<WorkflowNotificationDeliveryDto> history(String runId) {
        return deliveries
            .history(runId)
            .stream()
            .map(row ->
                new WorkflowNotificationDeliveryDto(row.getId(),
                    row.getEventType(),
                    row.getConnection(),
                    row.getState(),
                    row.getAttempts(),
                    row.getUpdatedAt(),
                    row.getResultCode() == null
                        ? null
                        : WorkflowNotificationResult.from(Code.valueOf(row.getResultCode()))))
            .toList();
    }

    @Override
    @Transactional
    public void retry(String runId, String deliveryId, String recipient) {
        WorkflowNotificationDeliveryDo row = deliveries.failed(runId,
            deliveryId);
        if (row == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NOTIFICATION_RETRY_CONFLICT);
        String payload = row.getPayload();
        if (recipient != null && !recipient.isBlank()) {
            QueuedMessage message = decode(payload,
                new TypeReference<QueuedMessage>() {});
            Notification saved = message.notification();
            WorkflowNotificationConnectionDo target = find(saved.target());
            String replacement = recipient.strip();
            if (replacement.length() > 200 ||
                !validRecipient(Channel.valueOf(target.getChannel()),
                    replacement)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NOTIFICATION_RECIPIENT_INVALID);
            }
            payload = encodeJson(new QueuedMessage(new Notification(saved.target(), replacement, saved.text()),
                    message.event()));
        }
        if (deliveries.requeue(runId,
                deliveryId,
                payload,
                row.getAttempts(),
                System.currentTimeMillis()) != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NOTIFICATION_RETRY_CONFLICT);
        }
        deliveries.allowRetry(deliveryId, row.getAttempts() + 1);
    }

    @Override
    public void deliverNext() {
        long now = System.currentTimeMillis();
        deliveries.expire(now);
        WorkflowNotificationDeliveryDo next = deliveries.next(now);
        long until = now + Duration.ofMinutes(2).toMillis();
        if (next == null || deliveries.claim(next.getId(), now, until) != 1) return;
        Code outcome;
        try {
            QueuedMessage message = decode(next.getPayload(),
                new TypeReference<QueuedMessage>() {});
            outcome = sendWithResult(message.notification(),
                message.event(),
                next.getId());
        } catch (RuntimeException failure) {
            outcome = Code.DELIVERY_FAILED;
        }
        Code diagnostic = outcome;
        long finished = System.currentTimeMillis();
        String state =
            outcome == Code.ACCEPTED
                ? "SENT"
                : outcome.retryable() &&
                    next.getAttempts() + 1 < next.getAttemptLimit()
                  ? "QUEUED"
                  : "FAILED";
        long available = "QUEUED".equals(state)
            ? finished +
              Duration.ofSeconds(next.getAttempts() == 0
                      ? options().firstDelay()
                      : options().laterDelay()).toMillis()
            : finished;
        transactions.executeWithoutResult(transaction -> {
            if (deliveries.finish(next.getId(),
                    until,
                    state,
                    available,
                    finished) == 1) {
                deliveries.saveDiagnostic(next.getId(), diagnostic.name());
            }
        });
    }

    private String encodeJson(Object input) {
        try {
            return mapper.writeValueAsString(input);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法保存流程通知", failure);
        }
    }

    private <T> T decode(String json, TypeReference<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取流程通知", failure);
        }
    }

    private record QueuedMessage(Notification notification, ObjectNode event) {}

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
            .timeout(Duration.ofSeconds(options().webhookSeconds()))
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
            HttpResponse<byte[]> response = pending.get(request.timeout().orElseThrow().toMillis(),
                TimeUnit.MILLISECONDS);
            JsonNode body;
            try {
                body = mapper.readTree(response.body());
            } catch (IOException malformed) {
                body = mapper.missingNode();
            }
            return new Reply(httpResult(response.statusCode()),
                body == null ? mapper.missingNode() : body);
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            return new Reply(transportFailure(interrupted),
                mapper.missingNode());
        } catch (ExecutionException | TimeoutException failed) {
            pending.cancel(true);
            return new Reply(transportFailure(failed), mapper.missingNode());
        }
    }

    private Code weCom(Reply reply) {
        return deliveryResult(reply,
            reply.body().path("errcode").asInt(-1) == 0);
    }

    private Code deliveryResult(Reply reply, boolean accepted) {
        return reply.result() == Code.ACCEPTED && !accepted
            ? Code.REJECTED
            : reply.result();
    }

    private Code httpResult(int status) {
        if (status >= 200 && status < 300) return Code.ACCEPTED;
        if (status >= 500 && status <= 599 && status != 504) return Code.PROVIDER_UNAVAILABLE;
        return switch (status) {
            case 401, 403 -> Code.AUTH_FAILED;
            case 408, 504 -> Code.TIMEOUT;
            case 429 -> Code.RATE_LIMITED;
            default -> Code.REJECTED;
        };
    }

    private Code transportFailure(Throwable failure) {
        for (int depth = 0; failure != null && depth < 12; depth++) {
            if (failure instanceof MailAuthenticationException ||
                failure instanceof AuthenticationFailedException) return Code.AUTH_FAILED;
            if (failure instanceof SocketTimeoutException ||
                failure instanceof HttpTimeoutException ||
                failure instanceof TimeoutException) return Code.TIMEOUT;
            if (failure instanceof SSLException) return Code.TLS_FAILED;
            if (failure instanceof UnknownHostException ||
                failure instanceof UnresolvedAddressException) return Code.DNS_FAILED;
            if (failure instanceof ConnectException) {
                if (failure.getCause() instanceof UnresolvedAddressException) return Code.DNS_FAILED;
                return Code.CONNECT_FAILED;
            }
            if (failure instanceof MailSendException mail &&
                mail.getMessageExceptions().length > 0) {
                failure = mail.getMessageExceptions()[0];
            } else if (failure instanceof MessagingException mail &&
                mail.getNextException() != null) {
                failure = mail.getNextException();
            } else {
                failure = failure.getCause();
            }
        }
        return Code.DELIVERY_FAILED;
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

    private WorkflowNotificationConnectionDto view(WorkflowNotificationConnectionDo row) {
        return new WorkflowNotificationConnectionDto(row.getId(),
            row.getName(),
            Channel.valueOf(row.getChannel()),
            row.getAddress(),
            row.getCorporation(),
            row.getAgentId(),
            row.getEncryptedSecret() != null,
            null,
            connections.recipient(row.getId()),
            null);
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
    }

    private record Reply(Code result, JsonNode body) {}
}
