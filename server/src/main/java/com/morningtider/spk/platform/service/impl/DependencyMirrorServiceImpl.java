package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.mapper.DependencyMirrorMapper;
import com.morningtider.spk.platform.mapper.DependencyMirrorMapper.Binding;
import com.morningtider.spk.platform.service.DependencyMirrorService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.vo.MirrorRequest;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 使用独立密钥域，来源与密文绑定，防止误用其他镜像凭据。
 */
@Service
public class DependencyMirrorServiceImpl implements DependencyMirrorService {

    @Resource
    private DependencyMirrorMapper mapper;

    @Resource
    private PlatformSettingsService settings;

    @Value("${SPK_DEPENDENCY_MASTER_KEY:${SPK_GIT_CREDENTIAL_MASTER_KEY:}}")
    private String key;

    @Override
    public List<Binding> bindings() {
        return mapper.bindings();
    }

    @Override
    public boolean canEncrypt() {
        return key.matches("[0-9a-f]{64}");
    }

    private TextEncryptor cipher(String origin) {
        if (!canEncrypt()) throw new BuildException(BuildErrorCode.BUILD_MIRROR_KEY);
        return Encryptors.delux(key + "|mirror|" + origin, "b569b06731a77af5");
    }

    @Override
    public String token(Binding item) {
        if (item.ciphertext() == null) return null;
        try {
            return cipher(item.origin()).decrypt(item.ciphertext());
        } catch (IllegalArgumentException | IllegalStateException error) {
            throw new BuildException(BuildErrorCode.BUILD_MIRROR_KEY, error);
        }
    }

    @Override
    @Transactional
    public void write(MirrorRequest request, String operator) {
        if (settings.automation().services().dependencyProxy() != null ||
            (request.clearToken() &&
                (request.token() != null || request.version() == null))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_MIRROR_FORBIDDEN);
        }
        String origin = request.origin();
        String secret =
            request.token() == null
                ? null
                : cipher(origin).encrypt(request.token());
        Binding row = new Binding(origin, secret, UUID.randomUUID().toString());
        if (mapper.write(row,
                request.clearToken(),
                request.version(),
                operator,
                System.currentTimeMillis()) != 1) throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
    }

    @Override
    @Transactional
    public void remove(MirrorRequest request) {
        if (settings
                .automation()
                .runtime()
                .routes()
                .stream()
                .anyMatch(route ->
                        route.source().equals(request.origin()) ||
                        route.destination().equals(request.origin()))) throw new BuildException(BuildErrorCode.BUILD_MIRROR_IN_USE);
        if (mapper.remove(request.origin(), request.version()) != 1) throw new BuildException(BuildErrorCode.BUILD_POLICY_CONFLICT);
    }
}
