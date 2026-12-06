package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.service.UpstreamWorkflowTriggerService;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowTriggerVo;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowTriggerVo.Receipt;
import jakarta.annotation.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 维护项目 Webhook，并以项目令牌接收外部执行请求。
 */
@RestController
public class UpstreamWorkflowTriggerController {

    private static final String MANAGE =
        "/api/admin/upstream/projects/{projectId}/workflow/webhook";

    @Resource
    private UpstreamWorkflowTriggerService triggers;

    /** 查看项目的 Webhook 状态。 */
    @GetMapping(MANAGE)
    public Result<UpstreamWorkflowTriggerVo> status(@PathVariable String projectId) {
        return ResultUtils.success(new UpstreamWorkflowTriggerVo(triggers.enabled(projectId), null));
    }

    /** 建立入口或轮换项目令牌。 */
    @PostMapping(MANAGE)
    public ResponseEntity<Result<UpstreamWorkflowTriggerVo>> issue(@PathVariable String projectId) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ResultUtils.success(new UpstreamWorkflowTriggerVo(true,
                        triggers.issue(projectId))));
    }

    /** 撤销项目令牌。 */
    @DeleteMapping(MANAGE)
    public Result<Void> revoke(@PathVariable String projectId) {
        triggers.revoke(projectId);
        return ResultUtils.success();
    }

    /**
     * 用项目令牌提交外部运行请求。
     *
     * @param projectId 目标项目
     * @param authorization Bearer 令牌请求头
     * @param event 客户端重试时保持不变的事件标识
     * @return 运行回执
     */
    @PostMapping("/api/public/workflows/{projectId}/runs")
    public ResponseEntity<Result<Receipt>> start(@PathVariable String projectId,
        @RequestHeader(name = HttpHeaders.AUTHORIZATION,
            required = false) String authorization,
        @RequestHeader(name = "Idempotency-Key", required = false) String event,
        @RequestParam(required = false) String entryId) {
        Run run = triggers.start(projectId, authorization, event, entryId);
        return ResponseEntity.accepted().body(ResultUtils.success(new Receipt(run.id(), run.state())));
    }
}
