package com.morningtider.spk.backup;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.backup.OfflineCredentialVerifier.Certificate;
import com.morningtider.spk.backup.OfflineCredentialVerifier.Group;
import com.morningtider.spk.backup.OfflineCredentialVerifier.Secret;
import com.morningtider.spk.backup.OfflineCredentialVerifier.Signing;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.component.SigningKeys.Generated;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.encrypt.Encryptors;

/**
 * 固定加密域与设备、镜像上下文必须与源记录匹配。
 */
class OfflineCredentialVerifierTest {

    @Test
    void restoredSignerMustMatchTheRegisteredCertificate() {
        String master = "aB".repeat(32);
        SigningKeys keys = SigningKeys.offline(master);
        Generated issuer = keys.create("fixture");
        Generated other = keys.create("fixture");
        Signing matching = new Signing(List.of(new Certificate(issuer.certificate(), issuer.sealed())),
            List.of());
        OfflineCredentialVerifier.verifySigning(matching, master);
        assertThrows(RuntimeException.class, () ->
            OfflineCredentialVerifier.verifySigning(matching,
                master.toLowerCase()));
        assertThrows(RuntimeException.class, () ->
            OfflineCredentialVerifier.verifySigning(matching, null));
        Signing swapped = new Signing(List.of(new Certificate(issuer.certificate(), other.sealed())),
            List.of());
        assertThrows(RuntimeException.class, () ->
            OfflineCredentialVerifier.verifySigning(swapped, master));
    }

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
