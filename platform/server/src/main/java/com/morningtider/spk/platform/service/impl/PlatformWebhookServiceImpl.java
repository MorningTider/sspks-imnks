package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;
import com.morningtider.spk.platform.entity.PlatformWebhookDeliveryDo;
import com.morningtider.spk.platform.mapper.PlatformWebhookMapper;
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
        "PACKAGE");

    @Resource
    private PlatformWebhookMapper deliveries;

    @Resource
    private ObjectMapper json;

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
        try {
            destinationHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算 Webhook 目标摘要",
                exception);
        }
    }

    @Override
    public void enqueue(PlatformWebhookEventDto event) {
        if (destination != null && categories.contains(event.category())) {
            try {
                deliveries.enqueue(event.id(),
                    destinationHash,
                    event.category(),
                    json.writeValueAsString(event),
                    event.occurredAt());
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("无法生成平台通知", exception);
            }
        }
    }

    @Override
    public PlatformWebhookStatusDto status() {
        if (destination == null) {
            return new PlatformWebhookStatusDto(false, List.of(), List.of());
        }
        List<PlatformWebhookStatusDto.Delivery> recent = deliveries
            .recent(destinationHash)
            .stream()
            .map(row ->
                "PENDING".equals(row.state()) &&
                !categories.contains(row.category())
                    ? new PlatformWebhookStatusDto.Delivery(row.eventId(),
                          row.category(),
                          "PAUSED",
                          row.attempts(),
                          row.lastStatus(),
                          null,
                          row.occurredAt())
                    : row)
            .toList();
        return new PlatformWebhookStatusDto(true,
            categories.stream().sorted().toList(),
            recent);
    }

    /**
     * 定期投递到期队列，网络失败或远端临时错误留下重试状态。
     */
    @Scheduled(fixedDelayString = "${SPK_WEBHOOK_POLL_MS:30000}")
    public void deliverPending() {
        if (destination == null) {
            return;
        }
        for (PlatformWebhookDeliveryDo pending : deliveries.due(destinationHash,
            Instant.now().toEpochMilli(),
            categories)) {
            String claim = UUID.randomUUID().toString();
            long now = Instant.now().toEpochMilli();
            if (deliveries.claim(pending.getEventId(), claim, now) != 1) {
                continue;
            }
            int status = send(pending);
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

    private int send(PlatformWebhookDeliveryDo pending) {
        try {
            HttpURLConnection connection = (HttpURLConnection) destination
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
                    pending.getEventId());
                if (!token.isBlank()) {
                    connection.setRequestProperty("Authorization",
                        "Bearer " + token);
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
