package com.morningtider.spk.backup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.signing.component.ArtifactManifest;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.component.SigningKeys.Generated;
import com.morningtider.spk.signing.entity.SigningItemDo;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 只为临时备份测试库创建一次性签名材料，不随服务端或演练工具发布。
 */
public final class OfflineSigningFixture {

    private OfflineSigningFixture() {}

    /**
     * 使用隔离测试环境中的主密钥和临时 SPK 元数据生成合成数据。
     *
     * @param args 无命令行输入
     * @throws IOException 读写管道失败
     */
    public static void main(String[] args) throws IOException {
        ObjectMapper json = new ObjectMapper();
        List<SigningItemDo> inputs = json.readValue(System.in,
            new TypeReference<>() {});
        SigningKeys keys = SigningKeys.offline(System.getenv("SPK_SIGNING_MASTER_KEY"));
        Generated issuer = keys.create("fixture");
        List<Map<String, Object>> signatures = inputs
            .stream()
            .map(input -> {
                SigningItemDo item = input.prepare(issuer.certificate(),
                    "fixture",
                    System.currentTimeMillis());
                byte[] signature = keys.sign(issuer.certificate(),
                    issuer.sealed(),
                    ArtifactManifest.bytes(item));
                return Map.<String, Object>of("id",
                    item.artifactId(),
                    "date",
                    item.signedAt(),
                    "signature",
                    signature);
            })
            .toList();
        json.writeValue(System.out,
            Map.of("issuer", issuer, "signatures", signatures));
    }
}
