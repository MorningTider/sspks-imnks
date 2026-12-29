package com.morningtider.spk.signing.component;

import com.morningtider.spk.signing.dto.SigningDto.CertificateFile;
import com.morningtider.spk.signing.dto.SigningDto.MasterKeySource;
import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.exception.SigningErrorCode;
import com.morningtider.spk.signing.exception.SigningException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.stereotype.Component;

/**
 * 独立的证书签发与密钥保护。只在初始化和轮换时调用同一 JDK 的 keytool。
 * 签发私钥按证书指纹分盐认证加密。验签不需要部署密钥。
 */
@Component
public class SigningKeys {

    private static final String ALGORITHM = "Ed25519";
    private static final String ALIAS = "sspks";
    private final Path keytool = Path.of(System.getProperty("java.home"),
        "bin",
        "keytool");
    private final SecureRandom random = new SecureRandom();

    @Value("${SPK_SIGNING_MASTER_KEY:}")
    private String masterKey;

    @Value("${SPK_SIGNING_MASTER_KEY_FILE:}")
    private String explicitFile = "";

    @Value("${spring.datasource.url:}")
    private String databaseUrl = "";

    private final byte[] reviewSalt = random.generateSeed(32);

    /**
     * 密钥来源与有效性，错误配置不能降级到自动生成。
     *
     * @return 可用于工作台的来源标记
     */
    public MasterKeySource source() {
        if (masterKey != null && !masterKey.isEmpty()) return masterKey.matches("[0-9a-fA-F]{64}")
            ? MasterKeySource.ENVIRONMENT
            : MasterKeySource.INVALID;
        try {
            if (!explicitFile.isEmpty()) {
                SigningKeyFile.read(Path.of(explicitFile));
                return MasterKeySource.FILE;
            }
            Path file = SigningKeyFile.managed(databaseUrl);
            if (Files.notExists(file.getParent(), LinkOption.NOFOLLOW_LINKS)) return MasterKeySource.MISSING;
            SigningKeyFile.read(file);
            return MasterKeySource.MANAGED;
        } catch (IOException
            | InvalidPathException
            | UnsupportedOperationException
            | SecurityException failure) {
            return MasterKeySource.INVALID;
        }
    }

    private String requireKey() {
        if (masterKey != null && !masterKey.isEmpty()) {
            if (!masterKey.matches("[0-9a-fA-F]{64}")) throw new SigningException(SigningErrorCode.KEY);
            return masterKey;
        }
        try {
            return SigningKeyFile.read(explicitFile.isEmpty()
                    ? SigningKeyFile.managed(databaseUrl)
                    : Path.of(explicitFile));
        } catch (IOException
            | InvalidPathException
            | UnsupportedOperationException
            | SecurityException failure) {
            throw new SigningException(SigningErrorCode.KEY, failure);
        }
    }

    /**
     * 仅向未配置的受管路径排他写入一次主密钥。
     */
    public void generateMasterKey() {
        if (source() != MasterKeySource.MISSING) throw new SigningException(SigningErrorCode.CHANGED);
        try {
            SigningKeyFile.create(SigningKeyFile.managed(databaseUrl), random);
        } catch (IOException
            | InvalidPathException
            | UnsupportedOperationException
            | SecurityException failure) {
            throw new SigningException(SigningErrorCode.KEY_STORAGE, failure);
        }
    }

    /**
     * 把确认绑定到本进程读取的密钥及本次影响清单，重启或换密钥后要求重新核对。
     *
     * @param snapshot 当次预检的受影响清单
     * @return 限本进程使用的预检标识
     */
    public String reviewId(String snapshot) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(reviewSalt);
            digest.update(requireKey().getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new SigningException(SigningErrorCode.KEY, failure);
        }
    }

    /**
     * 新证书的持久化材料。仅在服务内部使用。
     */
    public record Generated(SigningCertificateDo certificate, byte[] sealed) {}

    /**
     * 仅在独立进程恢复演练中使用调用方提供的部署密钥。
     *
     * @param masterKey 恢复环境提供的签名主密钥
     * @return 不依赖 Spring 的密钥校验器
     */
    public static SigningKeys offline(String masterKey) {
        SigningKeys keys = new SigningKeys();
        keys.masterKey = masterKey;
        return keys;
    }

    /**
     * 备份校验器仅使用运维进程配置的环境，禁止从备份目录自动选取密钥。
     *
     * @return 仅供离线验签的密钥组件
     */
    public static SigningKeys offlineFromEnvironment() {
        SigningKeys keys = offline(System.getenv("SPK_SIGNING_MASTER_KEY"));
        keys.explicitFile = System.getenv().getOrDefault("SPK_SIGNING_MASTER_KEY_FILE",
            "");
        return keys;
    }

    /** 检查独立主密钥格式。 */
    public boolean configured() {
        MasterKeySource current = source();
        return (current != MasterKeySource.INVALID &&
            current != MasterKeySource.MISSING);
    }

    /** 仅使用当前 JDK 自带工具。 */
    public boolean keytoolAvailable() {
        return Files.isRegularFile(keytool) && Files.isExecutable(keytool);
    }

    /**
     * 生成五年有效的自签 X.509 代码签名证书，临时密钥库使用单次随机密码。
     *
     * @param actor 签发人
     * @return 证书和私钥密文
     */
    public Generated create(String actor) {
        String encryptionKey = requireKey();
        if (!keytoolAvailable()) throw new SigningException(SigningErrorCode.KEYTOOL);
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        char[] password = HexFormat.of().formatHex(entropy).toCharArray();
        Arrays.fill(entropy, (byte) 0);
        try {
            Path dir = Files.createTempDirectory("sspks-signing-");
            Path store = dir.resolve("certificate.p12");
            try {
                String id = UUID.randomUUID().toString();
                generate(store, password, id);
                KeyStore keys = KeyStore.getInstance("PKCS12");
                try (InputStream in = Files.newInputStream(store)) {
                    keys.load(in, password);
                }
                X509Certificate cert = (X509Certificate) keys.getCertificate(ALIAS);
                byte[] der = cert.getEncoded();
                String fingerprint = fingerprint(der);
                SigningCertificateDo row = new SigningCertificateDo(id,
                    fingerprint,
                    der,
                    cert.getSubjectX500Principal().getName(),
                    "ACTIVE",
                    actor,
                    System.currentTimeMillis(),
                    cert.getNotAfter().getTime(),
                    null,
                    null,
                    null,
                    null);
                cert.checkValidity();
                certificate(row);
                byte[] pkcs8 = keys.getKey(ALIAS, password).getEncoded();
                try {
                    byte[] sealed = Encryptors.stronger(encryptionKey,
                        fingerprint).encrypt(pkcs8);
                    byte[] proof = sign(row, sealed, der);
                    if (!verify(cert, der, proof)) throw new SigningException(SigningErrorCode.KEY);
                    return new Generated(row, sealed);
                } finally {
                    Arrays.fill(pkcs8, (byte) 0);
                }
            } finally {
                Files.deleteIfExists(store);
                Files.deleteIfExists(dir);
            }
        } catch (IOException | GeneralSecurityException failure) {
            throw new SigningException(SigningErrorCode.KEYTOOL, failure);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private void generate(Path path,
        char[] password,
        String id) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(keytool.toString(),
            "-genkeypair",
            "-alias",
            ALIAS,
            "-keyalg",
            ALGORITHM,
            "-sigalg",
            ALGORITHM,
            "-validity",
            "1825",
            "-dname",
            "CN=SSPKS " + id,
            "-keystore",
            path.toString(),
            "-storetype",
            "PKCS12",
            "-storepass:env",
            "SSPKS_ONCE",
            "-ext",
            "KU=digitalSignature",
            "-ext",
            "EKU=codeSigning",
            "-ext",
            "BC=ca:false",
            "-noprompt");
        builder.environment().clear();
        builder.environment().put("SSPKS_ONCE", new String(password));
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process child = builder.start();
        try {
            child.getOutputStream().close();
            if (!child.waitFor(30, TimeUnit.SECONDS) || child.exitValue() != 0) throw new SigningException(SigningErrorCode.KEYTOOL);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SigningException(SigningErrorCode.KEYTOOL, interrupted);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private String fingerprint(byte[] der) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(der));
    }

    /**
     * 校验已登记的自签证书、用途和固定指纹。不从调用者提供的证书建立信任。
     *
     * @param row 平台登记的证书
     * @return 校验后的证书
     */
    public X509Certificate certificate(SigningCertificateDo row) {
        try {
            X509Certificate cert =
                (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(row.der()));
            if (!fingerprint(cert.getEncoded()).equals(row.fingerprint()) ||
                !Arrays.equals(cert.getEncoded(), row.der()) ||
                !ALGORITHM.equalsIgnoreCase(cert.getSigAlgName()) ||
                cert.getKeyUsage() == null ||
                !cert.getKeyUsage()[0] ||
                cert.getExtendedKeyUsage() == null ||
                !cert.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.3") ||
                !cert
                    .getSubjectX500Principal()
                    .getName()
                    .equals("CN=SSPKS " + row.id()) ||
                !cert
                    .getSubjectX500Principal()
                    .getName()
                    .equals(row.subject()) ||
                cert.getNotAfter().getTime() != row.expiresAt()) {
                throw new SigningException(SigningErrorCode.INVALID);
            }
            cert.verify(cert.getPublicKey());
            return cert;
        } catch (GeneralSecurityException failure) {
            throw new SigningException(SigningErrorCode.INVALID, failure);
        }
    }

    /**
     * 只解密当前签发所需的密钥，签名完成后清除临时明文。
     *
     * @param row 活动证书
     * @param sealed 密钥密文
     * @param bytes 原始清单字节
     * @return 签名字节
     */
    public byte[] sign(SigningCertificateDo row, byte[] sealed, byte[] bytes) {
        if (sealed == null || sealed.length < 32) throw new SigningException(SigningErrorCode.KEY);
        byte[] encoded = null;
        try {
            encoded = Encryptors.stronger(requireKey(),
                row.fingerprint()).decrypt(sealed);
            PrivateKey key = KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(encoded));
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(key);
            signer.update(bytes);
            return signer.sign();
        } catch (IllegalArgumentException
            | IllegalStateException
            | GeneralSecurityException failure) {
            throw new SigningException(SigningErrorCode.KEY, failure);
        } finally {
            if (encoded != null) Arrays.fill(encoded, (byte) 0);
        }
    }

    /**
     * 对确定的字节和受信任证书进行 Ed25519 校验。
     *
     * @param cert 校验后的证书
     * @param content 签名内容
     * @param signature 签名字节
     * @return 校验是否通过
     */
    public boolean verify(X509Certificate cert,
        byte[] content,
        byte[] signature) {
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(cert);
            verifier.update(content);
            return verifier.verify(signature);
        } catch (GeneralSecurityException invalid) {
            return false;
        }
    }

    /**
     * 导出已校验的证书和 SubjectPublicKeyInfo 公钥。
     *
     * @param row 平台登记的证书
     * @return 公开材料
     */
    public CertificateFile export(SigningCertificateDo row) {
        X509Certificate cert = certificate(row);
        return new CertificateFile(row.id(),
            row.fingerprint(),
            pem("CERTIFICATE", row.der()),
            pem("PUBLIC KEY", cert.getPublicKey().getEncoded()));
    }

    private String pem(String type, byte[] bytes) {
        String body = Base64.getMimeEncoder(64,
            "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(bytes);
        return ("-----BEGIN " +
            type +
            "-----\n" +
            body +
            "\n-----END " +
            type +
            "-----\n");
    }
}
