package com.morningtider.spk.portable.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.File;
import com.morningtider.spk.portable.dto.TransferDto.Preview;
import com.morningtider.spk.portable.dto.TransferDto.Publication;
import com.morningtider.spk.portable.dto.TransferDto.Request;
import com.morningtider.spk.portable.dto.TransferDto.Template;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowVo;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员专用的模板发布、文件迁移与独立草稿入口。
 */
@RestController
@RequestMapping("/api/admin/workflow-library")
public class WorkflowLibraryController {

    @Resource
    private WorkflowTransferService service;

    /**
     * 查询全部匹配的模板版本。
     *
     * @param keyword 名称或说明中的关键词
     * @return 匹配的全部模板版本
     */
    @GetMapping("/templates")
    public Result<List<Template>> templates(@RequestParam(defaultValue = "") String keyword) {
        return ResultUtils.success(service.templates(keyword));
    }

    /**
     * 追加已确认的模板版本。
     *
     * @param body 请求参数
     * @param actor 当前管理员
     * @return 已发布的模板版本
     */
    @PostMapping("/templates")
    public Result<Template> publish(@RequestBody Publication body,
        Principal actor) {
        return ResultUtils.success(service.publish(body, actor.getName()));
    }

    /**
     * 读取指定版本的声明。
     *
     * @param id 指定版本或草稿的标识
     * @param format 文件格式 JSON 或 YAML
     * @return 指定模板版本的声明
     */
    @GetMapping("/templates/{id}")
    public Result<Document> template(@PathVariable String id,
        @RequestParam(defaultValue = "JSON") String format) {
        return ResultUtils.success(service.template(id, format));
    }

    /**
     * 读取已保存工作流的脱敏声明。
     *
     * @param projectId 上游项目标识
     * @param format 文件格式 JSON 或 YAML
     * @return 脱敏后的声明及绑定需求
     */
    @GetMapping("/export")
    public Result<Document> export(@RequestParam String projectId,
        @RequestParam(defaultValue = "JSON") String format) {
        return ResultUtils.success(service.export(projectId, format));
    }

    /**
     * 检查上传文件的格式和需要重新绑定的参数。
     *
     * @param file 声明文件及格式
     * @return 规范化的声明及必填引用
     */
    @PostMapping("/inspect")
    public Result<Document> inspect(@RequestBody File file) {
        return ResultUtils.success(service.inspect(file.content(), file.format()));
    }

    /**
     * 比较目标项目与待导入声明，试验参数。
     *
     * @param body 请求参数
     * @return 校验结果与字段变化
     */
    @PostMapping("/preview")
    public Result<Preview> preview(@RequestBody Request body) {
        return ResultUtils.success(service.preview(body));
    }

    /**
     * 重新校验并保存独立草稿。
     *
     * @param body 请求参数
     * @param actor 当前管理员
     * @return 独立草稿概要
     */
    @PostMapping("/drafts")
    public Result<Draft> save(@RequestBody Request body, Principal actor) {
        return ResultUtils.success(service.save(body, actor.getName()));
    }

    /**
     * 查询项目可查看的草稿。
     *
     * @param projectId 上游项目标识
     * @return 独立草稿概要
     */
    @GetMapping("/drafts")
    public Result<List<Draft>> drafts(@RequestParam String projectId) {
        return ResultUtils.success(service.drafts(projectId));
    }

    /**
     * 加载草稿至编辑器，保持手动触发。
     *
     * @param id 指定版本或草稿的标识
     * @return 指定草稿
     */
    @GetMapping("/drafts/{id}")
    public Result<UpstreamWorkflowVo> draft(@PathVariable String id) {
        return ResultUtils.success(UpstreamWorkflowVo.from(service.draft(id)));
    }
}
