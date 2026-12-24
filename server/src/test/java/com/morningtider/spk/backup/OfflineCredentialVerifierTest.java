package com.morningtider.spk.backup;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.backup.OfflineCredentialVerifier.Group;
import com.morningtider.spk.backup.OfflineCredentialVerifier.Secret;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.encrypt.Encryptors;

/**
 * 固定加密域与设备、镜像上下文必须与源记录匹配。
 */
class OfflineCredentialVerifierTest {

    @Test
    void verifiesOriginalEncryptionDomain() {
        String key = "a".repeat(64);
        String device = "0".repeat(32);
        String cipher = Encryptors.delux(key, device).encrypt("sample");
        OfflineCredentialVerifier.decrypt(new Secret(Group.DEVICE, cipher, device),
            key);
        assertThrows(IllegalStateException.class, () ->
            OfflineCredentialVerifier.decrypt(new Secret(Group.DEVICE, cipher, "1".repeat(32)),
                key));
        String git = Encryptors.delux(key, "a3fc5917c6428bde").encrypt("sample");
        OfflineCredentialVerifier.decrypt(new Secret(Group.GIT, git, null),
            key);
        assertThrows(IllegalStateException.class, () ->
            OfflineCredentialVerifier.decrypt(new Secret(Group.SOURCE, git, null),
                key));
        String origin = "https://mirror.invalid";
        String mirror = Encryptors.delux(key + "|mirror|" + origin,
            "b569b06731a77af5").encrypt("sample");
        OfflineCredentialVerifier.decrypt(new Secret(Group.MIRROR, mirror, origin),
            key);
        assertThrows(IllegalStateException.class, () ->
            OfflineCredentialVerifier.decrypt(new Secret(Group.MIRROR, mirror, origin + "/"),
                key));
    }
}
