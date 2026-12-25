package com.morningtider.spk.gittransfer.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Confirmation;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Destination;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.service.GitWorkflowService;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.CompareRequest;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.Comparison;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.Link;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.LinkRequest;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.PreviewRequest;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.PushRequest;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.Sync;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员比较、导入和按次确认推送 Git 工作流。
 */
@RestController
@RequestMapping("/api/admin/workflow-git/{projectId}")
public class GitWorkflowController {

    @Resource
    private GitWorkflowService service;

    /**
     * 将指定提交的工作流与项目当前导出进行比较。
     *
     * @param projectId 目标项目
     * @param request Git 文件引用
     * @return 可继续预览的文档及字段变化
     */
    @PostMapping("/compare")
    public Result<Comparison> compare(@PathVariable String projectId,
        @RequestBody CompareRequest request) {
        return ResultUtils.success(Comparison.from(service.compare(projectId,
                    new Source(request.sourceProjectId(),
                        request.commit(),
                        request.path()))));
    }

    /**
     * 核对来源并关联草稿或已保存修订。
     *
     * @param projectId 目标项目
     * @param request 来源和目标引用
     * @param principal 登录管理员
     * @return 已核对的关联记录
     */
    @PostMapping("/link")
    public Result<Link> link(@PathVariable String projectId,
        @RequestBody LinkRequest request,
        Principal principal) {
        Source source = new Source(request.sourceProjectId(),
            request.commit(),
            request.path());
        Bind bind = new Bind(source,
            request.digest(),
            request.draftId(),
            request.expectedRevision());
        return ResultUtils.success(Link.from(service.link(projectId, bind, principal.getName())));
    }

    /**
     * 查询目标项目最近的 Git 关联。
     *
     * @param projectId 目标项目
     * @return 最近二十条来源记录
     */
    @GetMapping("/links")
    public Result<List<Link>> links(@PathVariable String projectId) {
        return ResultUtils.success(service.links(projectId).stream().map(Link::from).toList());
    }

    /**
     * 查看本项目指定分支头并对比已保存版本。
     *
     * @param projectId 项目
     * @param request 固定分支和路径
     * @param principal 当前管理员
     * @return 分支同步状态
     */
    @PostMapping("/preview")
    public Result<Sync> preview(@PathVariable String projectId,
        @RequestBody PreviewRequest request,
        Principal principal) {
        Destination target = new Destination(request.branch(), request.path());
        return ResultUtils.success(Sync.from(service.preview(projectId, target, principal.getName())));
    }

    /**
     * 按管理员单次确认写入本项目导出的文件。
     *
     * @param projectId 项目
     * @param request 固定的提交、修订和确认码
     * @param principal 当前管理员
     * @return 新提交关联
     */
    @PostMapping("/push")
    public Result<Link> push(@PathVariable String projectId,
        @RequestBody PushRequest request,
        Principal principal) {
        Destination target = new Destination(request.branch(), request.path());
        Confirmation confirmation = new Confirmation(target,
            request.parent(),
            request.expectedRevision(),
            request.digest(),
            request.ticket(),
            request.confirmWrite());
        return ResultUtils.success(Link.from(service.push(projectId, confirmation, principal.getName())));
    }
}
