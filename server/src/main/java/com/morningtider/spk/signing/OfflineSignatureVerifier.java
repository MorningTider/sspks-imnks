package com.morningtider.spk.signing;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.signing.component.ArtifactManifest;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.dto.SigningDto.CertificateFile;
import com.morningtider.spk.signing.dto.SigningDto.Detached;
import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.entity.SigningItemDo;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 只读本地文件的独立验签入口。不连接平台、数据库或网络，不加载签名私钥。
 * 信任来自调用者另行固定的证书指纹，离线环境无法获知最新撤销结果。
 */
public final class OfflineSignatureVerifier {

    private static final int LIMIT = 64 * 1024;
    private static final ObjectMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private OfflineSignatureVerifier() {}

    private record Header(String schema,
        String algorithm,
        String certificateId,
        String fingerprint,
        String artifactId,
        String packageId,
        String version,
        String arch,
        long sizeBytes,
        String sha256,
        long signedAt,
        String signer) {}

    /**
     * 参数顺序为 SPK 路径、导出的签名 JSON 和独立固定的证书指纹。
     *
     * @param args 三个位置参数，失败时返回非零退出状态
     */
    public static void main(String[] args) {
        if (args.length == 3 &&
            verify(Path.of(args[0]), Path.of(args[1]), args[2])) {
            System.out.println("SSPKS_OK 签名与文件一致，离线检查不包含证书撤销状态。");
            return;
        }
        System.err.println("SSPKS_INVALID 请核对 SPK、签名文件及可信证书指纹。");
        System.exit(1);
    }

    static boolean verify(Path spk, Path file, String pinned) {
        if (!pinned.matches("[a-f0-9]{64}") ||
            !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(spk, LinkOption.NOFOLLOW_LINKS)) return false;
        try (InputStream in = Files.newInputStream(file,
                LinkOption.NOFOLLOW_LINKS)) {
            byte[] envelope = in.readNBytes(LIMIT + 1);
            if (envelope.length > LIMIT) return false;
            Detached detached = JSON.readValue(envelope, Detached.class);
            Header header = JSON.readValue(detached.manifest(), Header.class);
            if (!pinned.equals(header.fingerprint()) ||
                !pinned.equals(detached.fingerprint()) ||
                header.signedAt() > System.currentTimeMillis() ||
                Files.size(spk) != header.sizeBytes()) return false;
            byte[] bytes = detached.manifest().getBytes(StandardCharsets.UTF_8);
            SigningItemDo item = new SigningItemDo(header.artifactId(),
                header.packageId(),
                header.version(),
                header.arch(),
                header.sizeBytes(),
                header.sha256(),
                header.certificateId(),
                pinned,
                header.signedAt(),
                header.signer(),
                detached.signature());
            if (!Arrays.equals(ArtifactManifest.bytes(item), bytes)) return false;
            X509Certificate certificate =
                (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(detached
                            .certificatePem()
                            .getBytes(StandardCharsets.US_ASCII)));
            SigningCertificateDo registered = new SigningCertificateDo(header.certificateId(),
                pinned,
                certificate.getEncoded(),
                certificate.getSubjectX500Principal().getName(),
                "OFFLINE",
                null,
                certificate.getNotBefore().getTime(),
                certificate.getNotAfter().getTime(),
                null,
                null,
                null,
                null);
            SigningKeys keys = SigningKeys.offline(null);
            CertificateFile validated = keys.export(registered);
            if (header.signedAt() < registered.createdAt() ||
                header.signedAt() > registered.expiresAt() ||
                !validated.certificatePem().equals(detached.certificatePem()) ||
                !validated.publicKeyPem().equals(detached.publicKeyPem()) ||
                !keys.verify(certificate,
                    bytes,
                    Base64.getDecoder().decode(detached.signature()))) return false;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DigestInputStream input = new DigestInputStream(Files.newInputStream(spk, LinkOption.NOFOLLOW_LINKS),
                    digest)) {
                return (input.transferTo(OutputStream.nullOutputStream()) ==
                        header.sizeBytes() &&
                    HexFormat.of()
                        .formatHex(digest.digest())
                        .equals(header.sha256()));
            }
        } catch (IOException
            | GeneralSecurityException
            | RuntimeException invalid) {
            return false;
        }
    }
}
