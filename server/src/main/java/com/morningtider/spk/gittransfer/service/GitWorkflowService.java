package com.morningtider.spk.gittransfer.service;

import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Comparison;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Confirmation;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Destination;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Link;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Sync;
import java.util.List;

/**
 * 从项目 Git 仓库同步流水线声明并登记来源，不检出源码、不自动修改活动工作流。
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

    /**
     * 对比分支头和已保存修订，检查上次确认之后的双边变更。
     *
     * @param projectId 仓库所属项目
     * @param destination 固定分支和相对路径
     * @param actor 本次操作人
     * @return 同步状态和经脱敏的导出内容
     */
    Sync preview(String projectId, Destination destination, String actor);

    /**
     * 仅在管理员确认且预览仍有效时推送已保存的修订并登记来源。
     *
     * @param projectId 仓库所属项目
     * @param confirmation 已确认的提交和本地修订
     * @param actor 本次操作人
     * @return 新提交与修订的关联
     */
    Link push(String projectId, Confirmation confirmation, String actor);
}
