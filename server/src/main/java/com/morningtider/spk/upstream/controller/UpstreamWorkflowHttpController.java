package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.Connection;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 提供可用于流水线节点的 HTTP 连接。
 */
@RestController
@RequestMapping("/api/admin/workflow-http")
public class UpstreamWorkflowHttpController {

    @Resource
    private UpstreamWorkflowHttp http;

    /** 列出连接名称及其可配置的能力。 */
    @GetMapping("/connections")
    public Result<List<Connection>> connections() {
        return ResultUtils.success(http.connections());
    }
}
