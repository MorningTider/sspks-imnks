package com.morningtider.spk.artifact.dto;

import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import java.util.List;
import lombok.Data;
import org.springframework.beans.BeanUtils;

/**
 * 供业务层传递的安装包信息。
 */
@Data
public class SpkArtifactDto {

    /**
     * 产物唯一标识。
     */
    private String id;

    /**
     * SPK 包标识。
     */
    private String packageId;

    /**
     * SPK 完整版本号。
     */
    private String version;

    /**
     * 声明的处理器架构。
     */
    private String arch;

    /**
     * 套件显示名称。
     */
    private String displayName;

    /**
     * 管理员设置的套件分类。
     */
    private String category;

    /**
     * 安装包 SHA-256 摘要。
     */
    private String sha256;

    /**
     * 安装包大小，单位字节。
     */
    private Long sizeBytes;

    /**
     * 安装包的审核、发布或归档状态。
     */
    private String state;

    /**
     * UTC 创建时间。
     */
    private String createdAt;

    private String maintainer;
    private String maintainerUrl;
    private String distributor;
    private String distributorUrl;
    private String description;
    private List<String> sources;
    private SpkLegacyEvidence legacyEvidence;
    private boolean publicReleaseBlocked;

    /**
     * 将数据记录转换为业务层传输对象。
     *
     * @param artifact 已读取的产物记录
     * @return 安装包业务数据
     */
    public static SpkArtifactDto from(SpkArtifactDo artifact) {
        SpkArtifactDto result = new SpkArtifactDto();
        BeanUtils.copyProperties(artifact, result);
        return result;
    }
}
