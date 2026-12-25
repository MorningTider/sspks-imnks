package com.morningtider.spk.gittransfer.service;

import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Comparison;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Link;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import java.util.List;

/**
 * 从已保存的 Git 仓库读取工作流文档并记录来源，不检出源码、不更改工作流。
 */
public interface GitWorkflowService {
    /**
     * 读取指定提交文件，比较目标项目当前可导出的配置。
     *
     * @param projectId 目标项目
     * @param source 来源项目、提交和相对路径
     * @return 经过迁移格式解析的文档和差异
     */
    Comparison compare(String projectId, Source source);

    /**
     * 重读来源文件，仅将已验证文档关联到同一项目的迁移草稿或内容完全一致的导出修订。
     *
     * @param projectId 目标项目
     * @param request 需要核对的摘要和引用
     * @param actor 当前管理员
     * @return 保存的关联
     */
    Link link(String projectId, Bind request, String actor);

    /**
     * 查看当前项目最近二十条来源记录。
     *
     * @param projectId 目标项目
     * @return 最近的记录
     */
    List<Link> links(String projectId);
}
