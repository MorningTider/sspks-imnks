package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.WorkflowLogMatch;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper.LogFilter;
import com.morningtider.spk.upstream.service.WorkflowLogSearchService;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理员跨运行搜索归档和节点日志。 */
@RestController
@RequestMapping("/api/admin/workflow-logs")
public class WorkflowLogSearchController {

    @Resource
    private WorkflowLogSearchService logs;

    /** 按关键词和可选范围分页检索日志。 */
    @GetMapping
    public Result<ListPage<WorkflowLogMatch>> search(@RequestParam String keyword,
        @RequestParam(defaultValue = "") String projectId,
        @RequestParam(defaultValue = "") String source,
        @RequestParam(required = false) Long from,
        @RequestParam(required = false) Long to,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(logs.search(new LogFilter(keyword.strip(), projectId, source, from, to),
                page,
                pageSize));
    }
}
