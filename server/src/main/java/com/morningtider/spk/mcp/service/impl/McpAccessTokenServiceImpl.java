package com.morningtider.spk.mcp.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto;
import com.morningtider.spk.mcp.entity.McpAccessTokenDo;
import com.morningtider.spk.mcp.exception.McpErrorCode;
import com.morningtider.spk.mcp.exception.McpException;
import com.morningtider.spk.mcp.mapper.McpAccessTokenMapper;
import com.morningtider.spk.mcp.service.McpAccessTokenService;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 仅保存随机令牌的摘要，并在每次调用时重新验证授权。 */
@Service
public class McpAccessTokenServiceImpl implements McpAccessTokenService {

    private static final String PREFIX = "sspks_mcp_";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Resource
    private McpAccessTokenMapper tokens;

    @Resource
    private UpstreamProjectMapper projects;

    @Override
    public List<McpAccessTokenDto> list() {
        return tokens
            .selectList(Wrappers.<McpAccessTokenDo>lambdaQuery().orderByDesc(McpAccessTokenDo::getIssuedAt))
            .stream()
            .map(this::view)
            .toList();
    }

    @Override
    public McpAccessTokenDto.Issued issue(String name,
        String projectId,
        boolean triggerAllowed,
        int expiresInDays) {
        if (name == null ||
            name.isBlank() ||
            name.strip().length() > 80 ||
            projectId == null ||
            projects.selectById(projectId) == null ||
            expiresInDays < 1 ||
            expiresInDays > 365) {
            throw new McpException(McpErrorCode.INVALID_TOKEN_CONFIGURATION);
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String secret =
            PREFIX +
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = System.currentTimeMillis();
        McpAccessTokenDo entry = new McpAccessTokenDo();
        entry.setId(UUID.randomUUID().toString());
        entry.setName(name.strip());
        entry.setProjectId(projectId);
        entry.setTriggerAllowed(triggerAllowed);
        entry.setIssuedAt(now);
        entry.setExpiresAt(now + Duration.ofDays(expiresInDays).toMillis());
        entry.setTokenDigest(digest(secret));
        tokens.insert(entry);
        return new McpAccessTokenDto.Issued(view(entry), secret);
    }

    @Override
    public void revoke(String id) {
        tokens.revoke(id, System.currentTimeMillis());
    }

    @Override
    public Optional<McpAccessTokenDto> authenticate(String authorization) {
        if (authorization == null ||
            authorization.length() != 7 + PREFIX.length() + 43 ||
            !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String secret = authorization.substring(7);
        if (!secret.startsWith(PREFIX)) {
            return Optional.empty();
        }
        McpAccessTokenDo entry = tokens.selectOne(Wrappers.<McpAccessTokenDo>lambdaQuery()
                .eq(McpAccessTokenDo::getTokenDigest, digest(secret))
                .isNull(McpAccessTokenDo::getRevokedAt)
                .gt(McpAccessTokenDo::getExpiresAt, System.currentTimeMillis()));
        return Optional.ofNullable(entry)
            .filter(token -> projects.selectById(token.getProjectId()) != null)
            .map(this::view);
    }

    private String digest(String secret) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(secret.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private McpAccessTokenDto view(McpAccessTokenDo entry) {
        return new McpAccessTokenDto(entry.getId(),
            entry.getName(),
            entry.getProjectId(),
            entry.isTriggerAllowed(),
            entry.getIssuedAt(),
            entry.getExpiresAt(),
            entry.getRevokedAt());
    }
}
