package com.morningtider.spk.platform.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.platform.dto.PlatformWebhookChannelDto;
import com.morningtider.spk.platform.entity.PlatformWebhookChannelDo;
import com.morningtider.spk.platform.exception.PlatformWebhookErrorCode;
import com.morningtider.spk.platform.exception.PlatformWebhookException;
import com.morningtider.spk.platform.mapper.PlatformWebhookChannelMapper;
import com.morningtider.spk.platform.service.PlatformWebhookChannelService;
import jakarta.annotation.Resource;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 校验并持久化管理台配置的 HTTPS 通道。
 */
@Service
public class PlatformWebhookChannelServiceImpl
    implements PlatformWebhookChannelService
{

    private static final Set<String> SUPPORTED = Set.of("UPSTREAM",
        "EXTERNAL",
        "OPERATIONS",
        "PACKAGE");

    @Resource
    private PlatformWebhookChannelMapper channels;

    @Value("${SPK_WEBHOOK_ALLOWED_HOSTS:}")
    private String allowedHosts;

    @Value("${SPK_WEBHOOK_MASTER_KEY:}")
    private String masterKey;

    @Override
    public List<PlatformWebhookChannelDto> list() {
        return channels
            .selectList(Wrappers.lambdaQuery(PlatformWebhookChannelDo.class).orderByAsc(PlatformWebhookChannelDo::getName,
                    PlatformWebhookChannelDo::getId))
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    @Transactional
    public PlatformWebhookChannelDto save(String id,
        PlatformWebhookChannelDto input,
        String token) {
        if (input.name() == null ||
            input.name().isBlank() ||
            input.name().length() > 120 ||
            input.name().chars().anyMatch(Character::isISOControl) ||
            input.categories() == null ||
            input.categories().isEmpty() ||
            input.categories().size() > 3 ||
            input
                .categories()
                .stream()
                .anyMatch(item -> item == null || !SUPPORTED.contains(item)) ||
            (token != null &&
                !token.isEmpty() &&
                (!token.matches("[A-Za-z0-9._~+/-]+=*") ||
                    token.length() > 4096))) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_INVALID);
        }
        if (id == null && channels.selectCount(null) >= 10) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_LIMIT);
        }
        URI destination = requireDestination(input.url());
        PlatformWebhookChannelDo previous = id == null ? null : find(id);
        PlatformWebhookChannelDo channel = new PlatformWebhookChannelDo();
        channel.setId(id == null ? UUID.randomUUID().toString() : id);
        channel.setName(input.name().strip());
        channel.setUrl(destination.toASCIIString());
        channel.setCategories(String.join(",",
                input.categories().stream().distinct().sorted().toList()));
        channel.setEnabled(input.enabled());
        if (token == null &&
            previous != null &&
            channel.getUrl().equals(previous.getUrl())) {
            channel.setEncryptedToken(previous.getEncryptedToken());
        } else if (token != null && !token.isEmpty()) {
            channel.setEncryptedToken(encryptor().encrypt(token));
        }
        if (previous == null) {
            channels.insert(channel);
        } else {
            channels.update(null,
                Wrappers.lambdaUpdate(PlatformWebhookChannelDo.class)
                    .eq(PlatformWebhookChannelDo::getId, id)
                    .set(PlatformWebhookChannelDo::getName, channel.getName())
                    .set(PlatformWebhookChannelDo::getUrl, channel.getUrl())
                    .set(PlatformWebhookChannelDo::getCategories,
                        channel.getCategories())
                    .set(PlatformWebhookChannelDo::isEnabled,
                        channel.isEnabled())
                    .set(PlatformWebhookChannelDo::getEncryptedToken,
                        channel.getEncryptedToken()));
        }
        return toDto(channel);
    }

    @Override
    public List<PlatformWebhookChannelDo> enabled() {
        return channels.selectList(Wrappers.lambdaQuery(PlatformWebhookChannelDo.class).eq(PlatformWebhookChannelDo::isEnabled,
                true));
    }

    @Override
    public PlatformWebhookChannelDo find(String id) {
        PlatformWebhookChannelDo channel = channels.selectById(id);
        if (channel == null) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_MISSING);
        }
        return channel;
    }

    @Override
    public URI requireDestination(String address) {
        URI uri;
        try {
            uri = URI.create(address == null ? "" : address);
        } catch (IllegalArgumentException exception) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_INVALID);
        }
        if (address == null ||
            address.length() > 2048 ||
            !"https".equalsIgnoreCase(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getUserInfo() != null ||
            uri.getRawQuery() != null ||
            uri.getFragment() != null ||
            (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_INVALID);
        }
        if (Arrays.stream(allowedHosts.split(",")).noneMatch(host ->
                host
                    .strip()
                    .toLowerCase(Locale.ROOT)
                    .equals(uri.getHost().toLowerCase(Locale.ROOT)))) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_HOST_DENIED);
        }
        return uri;
    }

    @Override
    public String token(PlatformWebhookChannelDo channel) {
        if (channel.getEncryptedToken() == null) {
            return "";
        }
        try {
            return encryptor().decrypt(channel.getEncryptedToken());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_KEY_INVALID);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) {
            throw new PlatformWebhookException(PlatformWebhookErrorCode.CHANNEL_KEY_INVALID);
        }
        return Encryptors.delux(masterKey, "e7f6336b9ed0aa71");
    }

    private PlatformWebhookChannelDto toDto(PlatformWebhookChannelDo row) {
        return new PlatformWebhookChannelDto(row.getId(),
            row.getName(),
            row.getUrl(),
            List.of(row.getCategories().split(",")),
            row.isEnabled(),
            row.getEncryptedToken() != null);
    }
}
