package com.morningtider.spk.artifact.vo;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.support.SpkVersion;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import org.springframework.beans.BeanUtils;

/**
 * 管理页面安装包信息，不直接暴露持久层对象。
 * 保持初版前端的下划线字段协议。
 */
@Data
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public class SpkArtifactVo {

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
    private String description;
    private List<String> sources;
    private boolean publicReleaseBlocked;

    /**
     * 将数据记录转换为独立的接口响应对象。
     *
     * @param artifact 业务层产物信息
     * @return 安装包响应
     */
    public static SpkArtifactVo from(SpkArtifactDto artifact) {
        SpkArtifactVo result = new SpkArtifactVo();
        BeanUtils.copyProperties(artifact, result);
        return result;
    }

    /**
     * 保留网页目录的套件顺序，并将每个套件的数字版本按从新到旧排列。
     *
     * @param artifacts 按入库时间排列的已发布产物
     * @return 网页目录中的产物列表
     */
    public static List<SpkArtifactVo> catalog(List<SpkArtifactDto> artifacts) {
        Map<String, List<SpkArtifactDto>> groups = new LinkedHashMap<>();
        for (SpkArtifactDto artifact : artifacts) {
            groups
                .computeIfAbsent(artifact.getPackageId(), id ->
                    new ArrayList<>())
                .add(artifact);
        }
        return groups
            .values()
            .stream()
            .flatMap(group -> group.stream().sorted(SpkArtifactVo::newestFirst))
            .map(SpkArtifactVo::from)
            .toList();
    }

    private static int newestFirst(SpkArtifactDto left, SpkArtifactDto right) {
        String leftVersion = left.getVersion();
        String rightVersion = right.getVersion();
        boolean leftNumeric = SpkVersion.isNumeric(leftVersion);
        boolean rightNumeric = SpkVersion.isNumeric(rightVersion);
        if (leftNumeric && rightNumeric) {
            return SpkVersion.compare(rightVersion, leftVersion);
        }
        return Boolean.compare(rightNumeric, leftNumeric);
    }
}
