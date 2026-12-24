package com.morningtider.spk.device.component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 配对码和长效凭证属于不同用途。存储和内部传递时只保留随机凭证的摘要。
 */
public final class AgentCredential {

    private static final SecureRandom RANDOM = new SecureRandom();

    private AgentCredential() {}

    /**
     * 签发随机配对码。
     *
     * @return 一次性凭证
     */
    public static String issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ("pair_" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
    }

    /**
     * 计算凭证的存储摘要。
     *
     * @param value 原始高熵凭证
     * @return SHA-256 十六进制文本
     */
    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
