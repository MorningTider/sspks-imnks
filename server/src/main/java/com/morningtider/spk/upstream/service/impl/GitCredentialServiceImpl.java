package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.upstream.dto.GitCredentialDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.entity.GitCredentialDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.GitCredentialMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import jakarta.annotation.Resource;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 加密保存 Git 凭证并提供管理元数据。
 */
@Service
public class GitCredentialServiceImpl implements GitCredentialService {

    @Resource
    private GitCredentialMapper mapper;

    @Value("${SPK_GIT_CREDENTIAL_MASTER_KEY:}")
    private String masterKey;

    @Override
    public List<GitCredentialDto> list() {
        String bound = mapper.githubApiBinding();
        return mapper
            .selectList(Wrappers.lambdaQuery(GitCredentialDo.class)
                    .select(GitCredentialDo::getId,
                        GitCredentialDo::getName,
                        GitCredentialDo::getOrigin,
                        GitCredentialDo::getUsername,
                        GitCredentialDo::getEnabled)
                    .orderByAsc(GitCredentialDo::getName))
            .stream()
            .map(record -> metadata(record, bound))
            .toList();
    }

    @Override
    @Transactional
    public GitCredentialDto save(String id,
        GitCredentialDto draft,
        String secret) {
        String origin = normalizeOrigin(draft.origin(), false);
        if (draft.name() == null ||
            draft.name().isBlank() ||
            draft.name().length() > 120 ||
            draft.username() == null ||
            draft.username().isBlank() ||
            draft.username().length() > 255 ||
            draft.username().contains(":") ||
            draft.username().chars().anyMatch(Character::isISOControl) ||
            (id == null && secret == null) ||
            (secret != null &&
                (secret.isBlank() ||
                    secret.length() > 4096 ||
                    secret.chars().anyMatch(Character::isISOControl)))) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_INVALID);
        }

        GitCredentialDo record =
            id == null ? new GitCredentialDo() : mapper.selectById(id);
        if (record == null) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_MISSING);
        }
        String bound = mapper.githubApiBinding();
        if (id != null &&
            !GITHUB_API.equals(origin) &&
            (id.equals(bound) || mapper.boundToGithubProject(id))) {
            throw new UpstreamException(UpstreamErrorCode.GITHUB_CREDENTIAL_BOUND);
        }
        if (secret == null && !origin.equals(record.getOrigin())) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_INVALID);
        }
        // 同一标识下换账号、重设密钥或停用后，历史任务不能借新授权重放。
        if (id != null &&
            (secret != null ||
                !draft.username().equals(record.getUsername()) ||
                !draft.enabled() ||
                !record.getEnabled())) {
            mapper.revokeRepairs(id);
        }
        record.setName(draft.name().strip());
        record.setOrigin(origin);
        record.setUsername(draft.username());
        record.setEnabled(draft.enabled());
        if (secret != null) {
            record.setEncryptedSecret(encryptor().encrypt(secret));
        }
        try {
            if (id == null) {
                record.setId(UUID.randomUUID().toString());
                mapper.insert(record);
            } else {
                mapper.updateById(record);
            }
        } catch (DuplicateKeyException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_NAME_CONFLICT);
        }
        return metadata(record, bound);
    }

    @Override
    public GitRepositoryAccessDto resolve(String id, String repository) {
        String origin = normalizeOrigin(repository, true);
        if (GITHUB_API.equals(origin)) {
            throw new UpstreamException(UpstreamErrorCode.GITHUB_CREDENTIAL_PURPOSE);
        }
        return resolveForOrigin(id, origin);
    }

    @Override
    public GitRepositoryAccessDto resolveGithubApi(String id) {
        return resolveForOrigin(id, GITHUB_API);
    }

    private GitRepositoryAccessDto resolveForOrigin(String id, String origin) {
        GitCredentialDo credential = mapper.selectById(id);
        if (credential == null) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_MISSING);
        }
        if (!credential.getEnabled()) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_DISABLED);
        }
        if (!credential.getOrigin().equals(origin)) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_ORIGIN_MISMATCH);
        }
        TextEncryptor encryptor = encryptor();
        try {
            return new GitRepositoryAccessDto(credential.getUsername(),
                encryptor.decrypt(credential.getEncryptedSecret()));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_DECRYPT_FAILED);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_KEY_MISSING);
        }
        return Encryptors.delux(masterKey, "a3fc5917c6428bde");
    }

    private String normalizeOrigin(String origin, boolean allowPath) {
        if (origin == null || origin.length() > 255) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_INVALID);
        }
        URI uri;
        try {
            uri = URI.create(origin.strip());
        } catch (IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_INVALID);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getRawUserInfo() != null ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null ||
            (!allowPath &&
                !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) ||
            uri.getPort() == 0 ||
            uri.getPort() > 65535) {
            throw new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_INVALID);
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return ("https://" +
            host +
            (uri.getPort() == -1 || uri.getPort() == 443
                ? ""
                : ":" + uri.getPort()));
    }

    private GitCredentialDto metadata(GitCredentialDo record, String bound) {
        return new GitCredentialDto(record.getId(),
            record.getName(),
            record.getOrigin(),
            record.getUsername(),
            record.getEnabled(),
            record.getId().equals(bound));
    }
}
