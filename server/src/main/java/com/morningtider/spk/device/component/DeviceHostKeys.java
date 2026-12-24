package com.morningtider.spk.device.component;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.UserInfo;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * 每次 SSH 连接独享，只接受管理员固定的主机公钥。探测模式故意拒绝认证。
 */
final class DeviceHostKeys implements HostKeyRepository {

    private final String expected;
    private String fingerprint;

    DeviceHostKeys(String expected) {
        this.expected = expected;
    }

    @Override
    public int check(String host, byte[] key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
            fingerprint =
                "SHA256:" +
                Base64.getEncoder().withoutPadding().encodeToString(digest);
            if (expected == null) return NOT_INCLUDED;
            return fingerprint.equals(expected) ? OK : CHANGED;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    String fingerprint() {
        return fingerprint;
    }

    @Override
    public String getKnownHostsRepositoryID() {
        return "device-pin";
    }

    @Override
    public HostKey[] getHostKey() {
        return new HostKey[0];
    }

    @Override
    public HostKey[] getHostKey(String host, String type) {
        return getHostKey();
    }

    @Override
    public void add(HostKey hostKey, UserInfo userInfo) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void remove(String host, String type) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void remove(String host, String type, byte[] key) {
        throw new UnsupportedOperationException();
    }
}
