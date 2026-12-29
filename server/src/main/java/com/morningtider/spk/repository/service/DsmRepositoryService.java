package com.morningtider.spk.repository.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.repository.dto.CatalogCreditDto;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import java.nio.file.Path;
import java.util.List;

/**
 * 为目标 DSM 版本生成套件目录。
 */
public interface DsmRepositoryService {
    /**
     * 查询目标设备在平台正式源中可见的最高兼容版本，不请求第三方源。
     *
     * @param firmware 完整 DSM 版本
     * @param target 设备机型与架构
     * @return 每个套件的唯一候选
     */
    List<SpkArtifactDto> compatiblePublished(String firmware, DsmTarget target);

    /** 查询包含署名的公开网页目录。 */
    List<SpkArtifactDto> listPublished();

    /**
     * 获取安装包所属套件的 DSM 分类。
     *
     * @param id 安装包标识
     * @return 选中的分类标识
     */
    List<String> dsmCategories(String id);

    /**
     * 设置安装包所属套件的 DSM 分类。
     *
     * @param id 安装包标识
     * @param categories 选中的标准分类，空列表表示清除
     */
    void saveDsmCategories(String id, List<String> categories);

    /** 查询指定版本的补充署名。 */
    CatalogCreditDto credit(String id);

    /** 修改指定版本的目录署名，全部留空时清除。 */
    void saveCredit(String id, CatalogCreditDto credit);

    /**
     * 查询已发布的兼容套件。
     *
     * @param firmware DSM 版本，由主版本、次版本和构建号组成
     * @param baseUrl 安装包下载地址的前缀
     * @param language DSM 界面语言
     * @param target 请求设备
     * @return DSM 套件源目录
     */
    DsmRepositoryVo catalog(String firmware,
        String baseUrl,
        String language,
        DsmTarget target);

    /**
     * 从已校验的单份产物生成验收目录，沿用正式套件源的兼容和呈现规则。
     *
     * @param artifact 指定安装包
     * @param file 已核对摘要的安装包路径
     * @param firmware DSM 版本
     * @param baseUrl 验收地址前缀
     * @param language DSM 界面语言
     * @param target 验收设备的完整机型及架构
     * @return 仅包含兼容的指定安装包的 DSM 目录
     */
    DsmRepositoryVo acceptanceCatalog(SpkArtifactDto artifact,
        Path file,
        String firmware,
        String baseUrl,
        String language,
        DsmTarget target);

    /**
     * 查询公开目录中符合 DS920+ 兼容声明的所有已发布版本。
     *
     * @param firmware DSM 版本，留空时仅筛选机型与有效的 DSM 7 兼容声明
     * @return 与筛选条件相符的安装包版本
     */
    List<SpkArtifactDto> listCompatible(String firmware);

    /**
     * 根据访客提供的目标机型查询兼容目录。
     *
     * @param firmware 可选固件版本
     * @param target 完整机型及芯片
     * @return 适用于该目标的所有公开版本
     */
    List<SpkArtifactDto> listCompatible(String firmware, DsmTarget target);

    /** 查询指定套件在目标 DSM 目录实际选中的版本。 */
    String offeredVersion(String firmware, String packageId);

    /**
     * 原子恢复目标版本，并下架会遮盖它的更高版本。
     *
     * @param firmware 目标 DSM 版本
     * @param packageId 套件标识
     * @param artifactId 回退目标安装包
     * @param expectedVersion 操作者确认的当前供源版本
     * @param actor 操作者账号
     * @return 回退后实际供源版本
     */
    String rollback(String firmware,
        String packageId,
        String artifactId,
        String expectedVersion,
        String actor);

    /**
     * 执行设备预览对应的供源回退。下架范围应与已确认的范围一致。
     *
     * @param firmware 当前设备固件
     * @param packageId 套件标识
     * @param artifactId 已批准的回退目标
     * @param expectedVersion 预览所见供源版本
     * @param actor 操作人
     * @param machine 已核对的机型
     * @param expectedRemoved 管理员确认下架的制品标识
     */
    void rollbackForDevice(String firmware,
        String packageId,
        String artifactId,
        String expectedVersion,
        String actor,
        DsmTarget machine,
        List<String> expectedRemoved);
}
