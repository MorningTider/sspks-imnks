package com.morningtider.spk.portable.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.Preview;
import com.morningtider.spk.portable.dto.TransferDto.Publication;
import com.morningtider.spk.portable.dto.TransferDto.Request;
import com.morningtider.spk.portable.dto.TransferDto.Template;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import java.util.List;

/**
 * 从已保存的工作流提取声明，并在新的项目环境中重新绑定。
 */
public interface WorkflowTransferService {
    /**
     * 导出已保存修订。
     *
     * @param projectId 上游项目标识
     * @param format 文件格式 JSON 或 YAML
     * @return 脱敏后的声明及绑定需求
     */
    Document export(String projectId, String format);

    /**
     * 解析并校验文件，返回格式化后的声明。
     *
     * @param content 声明文件正文
     * @param format 文件格式 JSON 或 YAML
     * @return 规范化的声明及必填引用
     */
    Document inspect(String content, String format);

    /**
     * 校验后返回可用于比较的规范化声明。
     *
     * @param content 声明文件正文
     * @param format 文件格式 JSON 或 YAML
     * @return 规范化的 JSON 结构
     */
    JsonNode normalized(String content, String format);

    /**
     * 检索全部可用模板版本。
     *
     * @param keyword 名称或说明中的关键词
     * @return 匹配的全部模板版本
     */
    List<Template> templates(String keyword);

    /**
     * 提交已预览声明为不可变模板版本。
     *
     * @param publication 模板描述、源项目和待确认版本
     * @param actor 当前管理员
     * @return 已发布的模板版本
     */
    Template publish(Publication publication, String actor);

    /**
     * 按标识读取指定模板版本。
     *
     * @param id 指定版本或草稿的标识
     * @param format 文件格式 JSON 或 YAML
     * @return 指定模板版本的声明
     */
    Document template(String id, String format);

    /**
     * 在目标项目上验证引用和节点。
     *
     * @param request 目标项目、源声明与重新绑定的参数
     * @return 校验结果与字段变化
     */
    Preview preview(Request request);

    /**
     * 仅保存独立草稿。
     *
     * @param request 目标项目、源声明与重新绑定的参数
     * @param actor 当前管理员
     * @return 独立草稿概要
     */
    Draft save(Request request, String actor);

    /**
     * 查询目标项目草稿。
     *
     * @param projectId 上游项目标识
     * @return 独立草稿概要
     */
    List<Draft> drafts(String projectId);

    /**
     * 读取并复核草稿，供编辑器显式应用。
     *
     * @param id 指定版本或草稿的标识
     * @return 指定草稿
     */
    UpstreamWorkflowDto draft(String id);
}
