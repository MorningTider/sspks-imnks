package com.morningtider.spk.signing.component;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.morningtider.spk.signing.entity.SigningItemDo;
import com.morningtider.spk.signing.exception.SigningErrorCode;
import com.morningtider.spk.signing.exception.SigningException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * 固定字段顺序和 UTF-8 编码。签发与导出使用完全相同的字节，不受平台 JSON 序列化配置影响。
 */
public final class ArtifactManifest {

    private static final JsonFactory JSON = new JsonFactory();

    private ArtifactManifest() {}

    /**
     * 构造不依赖可变发布状态和显示名称的独立清单。
     *
     * @param item 制品与签发元数据
     * @return 紧凑 JSON 字节
     */
    public static byte[] bytes(SigningItemDo item) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JsonGenerator json = JSON.createGenerator(bytes)) {
            json.writeStartObject();
            json.writeStringField("schema", "sspks.signature/v1");
            json.writeStringField("algorithm", "Ed25519");
            json.writeStringField("certificateId", item.certificateId());
            json.writeStringField("fingerprint", item.fingerprint());
            json.writeStringField("artifactId", item.artifactId());
            json.writeStringField("packageId", item.packageId());
            json.writeStringField("version", item.version());
            json.writeStringField("arch", item.arch());
            json.writeNumberField("sizeBytes", item.sizeBytes());
            json.writeStringField("sha256", item.sha256());
            json.writeNumberField("signedAt", item.signedAt());
            json.writeStringField("signer", item.signer());
            json.writeEndObject();
        } catch (IOException failure) {
            throw new SigningException(SigningErrorCode.INVALID, failure);
        }
        return bytes.toByteArray();
    }
}
