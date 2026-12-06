package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowTriggerService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 用项目专属令牌授权外部运行请求，数据库只持久化令牌摘要。
 */
@Service
public class UpstreamWorkflowTriggerServiceImpl
    implements UpstreamWorkflowTriggerService
{

    private static final Pattern TOKEN = Pattern.compile("Bearer ([A-Za-z0-9_-]{43})");
    private static final Pattern EVENT = Pattern.compile("[A-Za-z0-9._:/-]{1,128}");
    private final SecureRandom random = new SecureRandom();

    @Resource
    private UpstreamWorkflowMapper mapper;

    @Resource
    private UpstreamWorkflowService workflows;

    @Override
    public boolean enabled(String projectId) {
        return mapper.triggerDigest(projectId) != null;
    }

    @Override
    public String issue(String projectId) {
        if (mapper.selectById(projectId) == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(bytes);
        mapper.saveTrigger(projectId, HexFormat.of().formatHex(digest(token)));
        return token;
    }

    @Override
    public void revoke(String projectId) {
        mapper.removeTrigger(projectId);
    }

    @Override
    public Run start(String projectId,
        String authorization,
        String event,
        String entryId) {
        if (authorization == null || !TOKEN.matcher(authorization).matches()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TRIGGER_UNAUTHORIZED);
        }
        String expected = mapper.triggerDigest(projectId);
        if (expected == null ||
            !MessageDigest.isEqual(HexFormat.of().parseHex(expected),
                digest(authorization.substring("Bearer ".length())))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TRIGGER_UNAUTHORIZED);
        }
        if (event == null || !EVENT.matcher(event).matches()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TRIGGER_EVENT_INVALID);
        }
        return entryId == null
            ? workflows.startForEvent(projectId, "hook:" + event)
            : workflows.startEntry(projectId, entryId, "hook:" + event, true);
    }

    private byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
