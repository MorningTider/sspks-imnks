package com.morningtider.spk.gittransfer.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.service.GitWorkflowService;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.CompareRequest;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.Comparison;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.Link;
import com.morningtider.spk.gittransfer.vo.GitWorkflowVo.LinkRequest;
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
 * 管理员只读比较 Git 工作流和追溯导入、导出来源。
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
}
