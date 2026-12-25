package com.morningtider.spk.gittransfer.mapper;

import com.morningtider.spk.gittransfer.entity.GitWorkflowLinkDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 按项目和目标引用校验并记录固定提交的来源。
 */
@Mapper
public interface GitWorkflowMapper {
    /**
     * 关联必须指向同一目标项目和相同来源摘要的现有迁移草稿。
     *
     * @param projectId 目标项目
     * @param id 草稿标识
     * @param digest 已核对的规范文档摘要
     * @return 是否存在
     */
    boolean matchesDraft(@Param("projectId") String projectId,
        @Param("id") String id,
        @Param("digest") String digest);

    /**
     * 仅保存此前未关联过的目标和来源组合。
     *
     * @param row 已核实的来源
     * @return 本次插入数量
     */
    int save(GitWorkflowLinkDo row);

    /**
     * 精确读取已保存记录，包括重复操作首次写入的时间与操作者。
     *
     * @param row 目标和来源
     * @return 关联记录
     */
    GitWorkflowLinkDo find(GitWorkflowLinkDo row);

    /**
     * 按登记时间逆序查询。
     *
     * @param projectId 目标项目
     * @return 最近二十条关联记录
     */
    List<GitWorkflowLinkDo> list(@Param("projectId") String projectId);

    /**
     * 同步只信任同项目、同仓库路径上经核验的正式修订，草稿不能作为写入基线。
     *
     * @param projectId 目标项目
     * @param repository 项目仓库
     * @param path 流水线文件路径
     * @return 最近一次已核验的内容摘要
     */
    String lastDigest(@Param("projectId") String projectId,
        @Param("repository") String repository,
        @Param("path") String path);
}
