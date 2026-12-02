package com.morningtider.spk.repository.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import java.util.List;

/**
 * 为目标 DSM 版本生成套件目录。
 */
public interface DsmRepositoryService {
    /**
     * 查询已发布的兼容套件。
     *
     * @param firmware DSM 版本，由主版本、次版本和构建号组成
     * @param baseUrl 安装包下载地址的前缀
     * @param language DSM 界面语言
     * @return DSM 套件源目录
     */
    DsmRepositoryVo catalog(String firmware, String baseUrl, String language);

    /**
     * 查询公开目录中符合 DS920+ 兼容声明的所有已发布版本。
     *
     * @param firmware DSM 版本，留空时仅筛选机型与有效的 DSM 7 兼容声明
     * @return 与筛选条件相符的安装包版本
     */
    List<SpkArtifactDto> listCompatible(String firmware);
}
