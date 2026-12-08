package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理画布中可选择的通知连接。 */
@RestController
@RequestMapping("/api/admin/workflow-notifications/connections")
public class WorkflowNotificationController {

    @Resource
    private WorkflowNotificationService notifications;

    /** 查询通知连接及凭证配置状态。 */
    @GetMapping
    public Result<List<WorkflowNotificationConnectionDto>> list() {
        return ResultUtils.success(notifications.list());
    }

    /** 新建通知连接。 */
    @PostMapping
    public Result<WorkflowNotificationConnectionDto> create(@RequestBody WorkflowNotificationConnectionDto request) {
        return ResultUtils.success(notifications.save(null, request));
    }

    /** 修改通知连接。 */
    @PutMapping("/{id}")
    public Result<WorkflowNotificationConnectionDto> update(@PathVariable String id,
        @RequestBody WorkflowNotificationConnectionDto request) {
        return ResultUtils.success(notifications.save(id, request));
    }
}
