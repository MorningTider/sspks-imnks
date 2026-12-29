package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.GitForgeMapper;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import jakarta.annotation.Resource;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 只允许在部署授权的 HTTPS 来源内选择协议，不接受自定义 API 地址或令牌。 */
@Service
public class GitForgeCatalogImpl implements GitForgeCatalog {

    private static final String GITHUB = "https://github.com";

    @Value("${SPK_GIT_ALLOWED_ORIGINS:https://github.com}")
    private String allowedOrigins;

    @Resource
    private GitForgeMapper mapper;

    private List<String> authorized() {
        return Stream.concat(Stream.of(GITHUB),
            Arrays.stream(allowedOrigins.split(",")).map(String::strip))
            .filter(GitForgeCatalogImpl::valid)
            .distinct()
            .toList();
    }

    private static boolean valid(String value) {
        try {
            URI uri = URI.create(value);
            return (uri.getHost() != null &&
                uri.getPort() != 0 &&
                uri.getPort() <= 65535 &&
                value.equals(GitForge.origin(uri)));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    @Override
    public List<ForgeOriginDto> origins() {
        return authorized().stream().map(this::read).toList();
    }

    private ForgeOriginDto read(String origin) {
        ForgeOriginDto item = origin.equals(GITHUB)
            ? null
            : mapper.read(origin);
        return item == null
            ? new ForgeOriginDto(origin, GitForge.standard(origin).name(), 0)
            : item;
    }

    @Override
    public ForgeOriginDto resolve(String origin) {
        if (origin == null || !authorized().contains(origin)) throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_ORIGIN_DENIED);
        return read(origin);
    }

    @Override
    @Transactional
    public ForgeOriginDto update(ForgeOriginDto request) {
        ForgeOriginDto current = resolve(request.origin());
        if (GITHUB.equals(current.origin()) ||
            request.provider() == null ||
            !List.of("GIT", "GITEE", "GITLAB", "FORGEJO").contains(request.provider()) ||
            request.revision() < 0) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        if (request.revision() != current.revision() ||
            mapper.save(request) != 1) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        return read(request.origin());
    }
}
