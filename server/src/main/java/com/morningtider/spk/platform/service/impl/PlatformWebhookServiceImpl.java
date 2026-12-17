package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;
import com.morningtider.spk.platform.entity.PlatformWebhookChannelDo;
import com.morningtider.spk.platform.entity.PlatformWebhookDeliveryDo;
import com.morningtider.spk.platform.exception.PlatformWebhookException;
import com.morningtider.spk.platform.mapper.PlatformWebhookMapper;
import com.morningtider.spk.platform.service.PlatformWebhookChannelService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 以部署配置的 HTTPS 目标发送事件，处理短暂故障并记录结果。
 */
@Slf4j
@Service
public class PlatformWebhookServiceImpl implements PlatformWebhookService {

    private static final Set<String> SUPPORTED = Set.of("UPSTREAM",
        "EXTERNAL",
        "OPERATIONS",
        "PACKAGE");

    @Resource
    private PlatformWebhookMapper deliveries;

    @Resource
    private ObjectMapper json;

    @Resource
    private PlatformWebhookChannelService channels;

    @Value("${SPK_WEBHOOK_URL:}")
    private String url;

    @Value("${SPK_WEBHOOK_TOKEN:}")
    private String token;

    @Value("${SPK_WEBHOOK_CATEGORIES:}")
    private String categoryList;

    private URI destination;
    private String destinationHash;
    private Set<String> categories;

    /**
     * 验证部署提供的接收地址和分类。
     */
    @PostConstruct
    public void configure() {
        if (url.isBlank()) {
            return;
        }
        try {
            destination = URI.create(url);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Webhook 地址格式无效");
        }
        if (!"https".equalsIgnoreCase(destination.getScheme()) ||
            destination.getHost() == null ||
            destination.getUserInfo() != null ||
            destination.getRawQuery() != null ||
            destination.getFragment() != null ||
            url.length() > 2048 ||
            token.length() > 4096 ||
            token.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalStateException("Webhook 地址或令牌格式无效");
        }
        categories = Arrays.stream(categoryList.split(","))
            .map(String::strip)
            .filter(category -> !category.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
        if (categories.isEmpty() || !SUPPORTED.containsAll(categories)) {
            throw new IllegalStateException("Webhook 订阅类别无效");
        }
        destinationHash = hash(url);
    }

    @Override
    public void enqueue(PlatformWebhookEventDto event) {
        if (destination != null && categories.contains(event.category())) {
            enqueue(event, event.id(), destinationHash);
        }
        for (PlatformWebhookChannelDo channel : channels.enabled()) {
            if (channelCategories(channel).contains(event.category())) {
                enqueue(event,
                    channel.getId() + ":" + event.id(),
                    channelHash(channel));
            }
        }
    }

    private void enqueue(PlatformWebhookEventDto event,
        String deliveryId,
        String targetHash) {
        try {
            deliveries.enqueue(deliveryId,
                targetHash,
                event.category(),
                json.writeValueAsString(event),
                event.occurredAt());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法生成平台通知", exception);
        }
    }

    @Override
    public PlatformWebhookStatusDto status() {
        return destination == null
            ? new PlatformWebhookStatusDto(false, List.of(), List.of())
            : status(true, destinationHash, categories);
    }

    @Override
    public PlatformWebhookStatusDto status(String id) {
        PlatformWebhookChannelDo channel = channels.find(id);
        return status(channel.isEnabled(),
            channelHash(channel),
            channelCategories(channel));
    }

    private PlatformWebhookStatusDto status(boolean enabled,
        String targetHash,
        Set<String> subscribed) {
        List<PlatformWebhookStatusDto.Delivery> recent = deliveries
            .recent(targetHash)
            .stream()
            .map(row ->
                "PENDING".equals(row.state()) &&
                (!enabled || !subscribed.contains(row.category()))
                    ? new PlatformWebhookStatusDto.Delivery(row.eventId(),
                          row.category(),
                          "PAUSED",
                          row.attempts(),
                          row.lastStatus(),
                          null,
                          row.occurredAt())
                    : row)
            .toList();
        return new PlatformWebhookStatusDto(enabled,
            subscribed.stream().sorted().toList(),
            recent);
    }

    private Set<String> channelCategories(PlatformWebhookChannelDo channel) {
        return Set.of(channel.getCategories().split(","));
    }

    private String channelHash(PlatformWebhookChannelDo channel) {
        return hash(channel.getId() + "\n" + channel.getUrl());
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算 Webhook 目标摘要",
                exception);
        }
    }

    /**
     * 定期投递到期队列，网络失败或远端临时错误留下重试状态。
     */
    @Scheduled(fixedDelayString = "${SPK_WEBHOOK_POLL_MS:30000}")
    public void deliverPending() {
        if (destination != null) {
            deliver(destination,
                token,
                deliveries.due(destinationHash,
                    Instant.now().toEpochMilli(),
                    categories));
        }
        for (PlatformWebhookChannelDo channel : channels.enabled()) {
            try {
                String targetHash = channelHash(channel);
                Set<String> subscribed = channelCategories(channel);
                List<PlatformWebhookDeliveryDo> pending = deliveries.due(targetHash,
                    Instant.now().toEpochMilli(),
                    subscribed);
                if (!pending.isEmpty()) {
                    deliver(channels.requireDestination(channel.getUrl()),
                        channels.token(channel),
                        pending);
                }
            } catch (PlatformWebhookException exception) {
                log.warn("Webhook 通道 {} 暂停投递，错误码 {}",
                    channel.getId(),
                    exception.getErrorCode());
            }
        }
    }

    private void deliver(URI uri,
        String authorization,
        List<PlatformWebhookDeliveryDo> batch) {
        for (PlatformWebhookDeliveryDo pending : batch) {
            String claim = UUID.randomUUID().toString();
            long now = Instant.now().toEpochMilli();
            if (deliveries.claim(pending.getEventId(), claim, now) != 1) {
                continue;
            }
            int status = send(uri, authorization, pending);
            boolean delivered = status >= 200 && status < 300;
            boolean retry =
                !delivered &&
                pending.getAttempts() < 2 &&
                (status == 0 ||
                    status == 429 ||
                    (status >= 500 && status < 600));
            String state = delivered
                ? "DELIVERED"
                : retry
                  ? "PENDING"
                  : "FAILED";
            long next = now + (pending.getAttempts() + 1L) * 60000;
            deliveries.finish(pending.getEventId(), claim, state, status, next);
            if (!delivered) {
                log.warn("Webhook 事件 {} 投递状态 {}，HTTP {}",
                    pending.getEventId(),
                    state,
                    status);
            }
        }
    }

    private int send(URI uri,
        String authorization,
        PlatformWebhookDeliveryDo pending) {
        try {
            HttpURLConnection connection = (HttpURLConnection) uri
                .toURL()
                .openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(4000);
                connection.setReadTimeout(4000);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type",
                    "application/json");
                connection.setRequestProperty("Idempotency-Key",
                    pending.getSourceEventId());
                if (!authorization.isBlank()) {
                    connection.setRequestProperty("Authorization",
                        "Bearer " + authorization);
                }
                byte[] payload = pending
                    .getPayload()
                    .getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(payload.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(payload);
                }
                return connection.getResponseCode();
            } finally {
                connection.disconnect();
            }
        } catch (IOException exception) {
            return 0;
        }
    }
}
