package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitoredRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.MonitorFilter;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理员查看跨项目运行和审批等待。 */
@RestController
@RequestMapping("/api/admin/workflow-runs")
public class WorkflowRunMonitorController {

    @Resource
    private UpstreamWorkflowService workflow;

    /** 跨项目查询真实的上游检查，包括尚未生成运行的失败与补查。 */
    @GetMapping("/checks")
    public Result<ListPage<ScheduleCheck>> checks(@RequestParam(defaultValue = "") String projectId,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String outcome,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(workflow.scheduleHistory(projectId,
                null,
                keyword,
                outcome,
                page,
                pageSize));
    }

    /** 按状态、项目、入口类型及入队时间范围查询运行记录。 */
    @GetMapping
    public Result<ListPage<MonitoredRun>> page(@RequestParam(defaultValue = "") String projectId,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "ATTENTION") String state,
        @RequestParam(defaultValue = "") String trigger,
        @RequestParam(required = false) Long from,
        @RequestParam(required = false) Long to,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(workflow.monitored(new MonitorFilter(projectId, keyword, state, trigger, from, to),
                page,
                pageSize));
    }
}
