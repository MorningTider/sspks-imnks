package com.morningtider.spk.device.component;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Component;

/**
 * 使用独立部署密钥和设备专属盐加密凭证。不同设备间不能交换密文。
 */
@Component
public class DeviceCredentials {

    @Value("${SPK_DEVICE_MASTER_KEY:}")
    private String masterKey;

    /**
     * 校验设备认证材料并加密。
     *
     * @param id 设备标识
     * @param authType 认证方式
     * @param secret 管理员输入
     * @return 设备专属密文
     */
    public String encrypt(String id, String authType, String secret) {
        if (secret.isBlank() ||
            secret.length() > 65536 ||
            secret.indexOf(0) >= 0) {
            throw new DeviceException(DeviceErrorCode.BAD_SECRET);
        }
        if ("PRIVATE_KEY".equals(authType)) {
            JSch ssh = new JSch();
            loadIdentity(ssh, secret);
            ssh.getIdentityRepository().removeAll();
        }
        return encryptor(id).encrypt(secret);
    }

    /**
     * 只在有指纹约束的内部操作中解密。
     *
     * @param row 已登记设备
     * @return 当前连接使用的认证材料
     */
    public String decrypt(DeviceDo row) {
        if (row.getCiphertext() == null) {
            throw new DeviceException(DeviceErrorCode.NO_CREDENTIAL);
        }
        try {
            return encryptor(row.getId()).decrypt(row.getCiphertext());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new DeviceException(DeviceErrorCode.KEY, e);
        }
    }

    static void loadIdentity(JSch ssh, String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        try {
            ssh.addIdentity("device", bytes, null, null);
            if (ssh
                    .getIdentityRepository()
                    .getIdentities()
                    .stream()
                    .noneMatch(key -> !key.isEncrypted())) {
                throw new DeviceException(DeviceErrorCode.BAD_SECRET);
            }
        } catch (JSchException | IllegalArgumentException e) {
            throw new DeviceException(DeviceErrorCode.BAD_SECRET, e);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private TextEncryptor encryptor(String id) {
        if (!masterKey.matches("[0-9a-fA-F]{64}")) {
            throw new DeviceException(DeviceErrorCode.KEY);
        }
        return Encryptors.delux(masterKey, id.replace("-", ""));
    }
}
