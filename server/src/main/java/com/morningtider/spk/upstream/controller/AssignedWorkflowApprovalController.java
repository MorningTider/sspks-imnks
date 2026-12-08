package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalTask;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 为受指派的已登录账号提供独立的流程审批入口。
 */
@RestController
@RequestMapping("/api/account/workflow-approvals/{projectId}/{runId}/{nodeId}")
public class AssignedWorkflowApprovalController {

    @Resource
    private UpstreamWorkflowService workflows;

    /** 查看当前账号的审批待办及已提交结果。 */
    @GetMapping
    public Result<ApprovalTask> read(@PathVariable String projectId,
        @PathVariable String runId,
        @PathVariable String nodeId,
        Principal actor) {
        return ResultUtils.success(workflows.approvalTask(projectId, runId, nodeId, actor.getName()));
    }

    /** 由服务端验证当前账号身份并提交审批决定。 */
    @PostMapping
    public Result<Void> decide(@PathVariable String projectId,
        @PathVariable String runId,
        @PathVariable String nodeId,
        @RequestBody ApprovalDecision decision,
        Principal actor) {
        workflows.decideAssigned(projectId,
            runId,
            nodeId,
            actor.getName(),
            decision);
        return ResultUtils.success();
    }
}
