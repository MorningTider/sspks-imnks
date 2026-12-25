package com.morningtider.spk.channel.component;

import com.morningtider.spk.channel.exception.ChannelErrorCode;
import com.morningtider.spk.channel.exception.ChannelException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 仅采信 TLS 容器验证的客户端证书。转发场景须先核实代理自身的双向 TLS 证书。
 */
@Component
public class ChannelClientIdentity {

    private static final String HEADER = "X-SSPKS-Client-Cert";

    @Value("${SPK_CHANNEL_PROXY_CERT_SHA256:}")
    private String proxyFingerprint;

    /**
     * 提取直连证书或受信代理验证的设备叶证书指纹。
     *
     * @param request 当前连接的请求
     * @return 十六进制 SHA-256，未提供客户端证书时为空
     * @throws ChannelException 转发链不受信、证书格式无效或证书过期
     */
    public String certificate(HttpServletRequest request) {
        Enumeration<String> values = request.getHeaders(HEADER);
        Object peer = request.getAttribute("jakarta.servlet.request.X509Certificate");
        try {
            String direct =
                request.isSecure() &&
                peer instanceof X509Certificate[] chain &&
                chain.length > 0
                    ? fingerprint(chain[0])
                    : null;
            if (direct == null || !direct.equalsIgnoreCase(proxyFingerprint)) {
                if (values.hasMoreElements()) throw new ChannelException(ChannelErrorCode.DENIED);
                return direct;
            }
            if (!values.hasMoreElements()) return null;
            String encoded = values.nextElement();
            if (values.hasMoreElements() || encoded.length() > 8192) throw new ChannelException(ChannelErrorCode.DENIED);
            String pem = URLDecoder.decode(encoded,
                StandardCharsets.UTF_8).trim();
            if (!pem.startsWith("-----BEGIN CERTIFICATE-----") ||
                !pem.endsWith("-----END CERTIFICATE-----")) {
                throw new ChannelException(ChannelErrorCode.DENIED);
            }
            ByteArrayInputStream input = new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII));
            X509Certificate client =
                (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
            if (input.available() != 0) throw new ChannelException(ChannelErrorCode.DENIED);
            String fingerprint = fingerprint(client);
            if (direct.equals(fingerprint)) throw new ChannelException(ChannelErrorCode.DENIED);
            return fingerprint;
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            throw new ChannelException(ChannelErrorCode.DENIED);
        }
    }

    private String fingerprint(X509Certificate certificate) throws GeneralSecurityException {
        certificate.checkValidity();
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
    }
}
