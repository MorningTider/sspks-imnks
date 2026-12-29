package com.morningtider.spk.backup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.auth.config.SecurityConfiguration;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.signing.component.ArtifactManifest;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.entity.SigningItemDo;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.encrypt.Encryptors;

/**
 * 供隔离恢复演练使用的离线校验入口。只读取受限管道和进程环境，不启动应用、网络或调度。
 */
public final class OfflineCredentialVerifier {

    private OfflineCredentialVerifier() {}

    /**
     * 对备份中的管理员哈希和每个模块的密文执行与平台一致的校验。只输出固定结果。
     *
     * @param args 不接受命令行凭证
     */
    public static void main(String[] args) {
        try {
            Request request = new ObjectMapper().readValue(System.in,
                Request.class);
            verify(request);
            if (request.downloads() != null) verifyDownloads(request);
            System.out.println("SSPKS_OK");
        } catch (RuntimeException | IOException | NoSuchAlgorithmException e) {
            System.err.println("备份凭证校验失败");
            System.exit(1);
        }
    }

    static void verify(Request request) {
        if (request.adminHash() != null) {
            String password = System.getenv("SSPKS_DRILL_PASSWORD");
            if (password == null || !request.adminHash().startsWith("{bcrypt}")) throw new IllegalArgumentException();
            AuthenticationManager login =
                new SecurityConfiguration().accountAuthenticationManager(name ->
                    User.withUsername(name)
                        .password(request.adminHash())
                        .roles("ADMIN")
                        .build());
            login.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(request.admin(),
                    password));
        }
        for (Secret item : request.secrets()) {
            String key = System.getenv(item.group().key);
            if (item.group() == Group.MIRROR && key == null) key =
                System.getenv(Group.GIT.key);
            if (key == null ||
                !key.matches(item.group() == Group.DEVICE
                        ? "[0-9a-fA-F]{64}"
                        : "[0-9a-f]{64}")) {
                throw new IllegalArgumentException();
            }
            decrypt(item, key);
        }
        if (request.signing() != null) verifySigningRecords(request.signing(),
            SigningKeys.offlineFromEnvironment());
    }

    // 恢复时保留已撤销的历史签名证据。允许供源的范围由接口演练按当前信任策略另行核实。
    static void verifySigning(Signing signing, String masterKey) {
        verifySigningRecords(signing, SigningKeys.offline(masterKey));
    }

    private static void verifySigningRecords(Signing signing,
        SigningKeys keys) {
        Map<String, Issuer> issuers = new HashMap<>();
        int active = 0;
        for (Certificate entry : signing.certificates()) {
            SigningCertificateDo row = entry.certificate();
            X509Certificate x509 = keys.certificate(row);
            if (issuers.put(row.id(), new Issuer(row, x509)) != null) throw new IllegalArgumentException();
            if ("ACTIVE".equals(row.status())) {
                active++;
                byte[] proof = keys.sign(row, entry.sealed(), row.der());
                if (!keys.verify(x509, row.der(), proof)) throw new IllegalArgumentException();
            } else if (entry.sealed() != null) throw new IllegalArgumentException();
        }
        if (active != 1) throw new IllegalArgumentException();
        for (SigningItemDo item : signing.history()) {
            Issuer issuer = issuers.get(item.certificateId());
            if (issuer == null ||
                !issuer.row().fingerprint().equals(item.fingerprint()) ||
                item.signedAt() < issuer.row().createdAt() ||
                item.signedAt() < issuer.x509().getNotBefore().getTime() ||
                item.signedAt() > issuer.row().expiresAt() ||
                (issuer.row().retiredAt() != null &&
                    item.signedAt() > issuer.row().retiredAt()) ||
                !keys.verify(issuer.x509(),
                    ArtifactManifest.bytes(item),
                    Base64.getDecoder().decode(item.signature()))) {
                throw new IllegalArgumentException();
            }
        }
    }

    private static void verifyDownloads(Request request)
        throws IOException, NoSuchAlgorithmException
    {
        Path storage = Path.of(request.storage());
        FileDownloadResponse downloads = new FileDownloadResponse();
        for (Download item : request.downloads()) {
            if (!item.id().matches("[A-Za-z0-9_][A-Za-z0-9_-]{0,127}")) throw new IOException();
            String name = item.id() + ".spk";
            Path file = storage.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
            ResponseEntity<Resource> response = downloads.create(file,
                name,
                item.sha256());
            if (response.getStatusCode().value() != 200 ||
                !("\"" + item.sha256() + "\"").equals(response.getHeaders().getETag())) {
                throw new IOException();
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream stream = new DigestInputStream(response.getBody().getInputStream(),
                    digest)) {
                if (stream.transferTo(OutputStream.nullOutputStream()) !=
                    item.size()) throw new IOException();
            }
            if (!item.sha256().equals(HexFormat.of().formatHex(digest.digest()))) throw new IOException();
        }
    }

    static void decrypt(Secret item, String key) {
        String salt = item.group().salt;
        if (item.group() == Group.DEVICE) {
            salt = item.context().replace("-", "");
            if (!salt.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        }
        if (item.group() == Group.MIRROR) key += "|mirror|" + item.context();
        Encryptors.delux(key, salt).decrypt(item.ciphertext());
    }

    /**
     * 只允许平台当前使用的密钥及其对应加密域。
     */
    enum Group {
        AI("SPK_AI_MASTER_KEY", "bf02b1cb7a39dc35"),
        MCP("SPK_AI_MASTER_KEY", "432a27abf8bb10ae"),
        GIT("SPK_GIT_CREDENTIAL_MASTER_KEY", "a3fc5917c6428bde"),
        SOURCE("SPK_EXTERNAL_SOURCE_MASTER_KEY", "49bf9a63db4855b8"),
        WEBHOOK("SPK_WEBHOOK_MASTER_KEY", "e7f6336b9ed0aa71"),
        NOTIFICATION("SPK_WEBHOOK_MASTER_KEY", "9307ae429c8012af"),
        MIRROR("SPK_DEPENDENCY_MASTER_KEY", "b569b06731a77af5"),
        DEVICE("SPK_DEVICE_MASTER_KEY", null);

        private final String key;
        private final String salt;

        Group(String key, String salt) {
            this.key = key;
            this.salt = salt;
        }
    }

    record Secret(Group group, String ciphertext, String context) {}

    record Download(String id, String sha256, long size) {}

    record Signing(List<Certificate> certificates,
        List<SigningItemDo> history) {}

    record Certificate(SigningCertificateDo certificate, byte[] sealed) {}

    private record Issuer(SigningCertificateDo row, X509Certificate x509) {}

    record Request(String admin,
        String adminHash,
        List<Secret> secrets,
        String storage,
        List<Download> downloads,
        Signing signing) {}
}
