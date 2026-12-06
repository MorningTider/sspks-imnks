package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.component.UpstreamWorkflowPorts;
import com.morningtider.spk.upstream.component.UpstreamWorkflowPorts.Contract;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 向画布提供内置节点输入输出类型。
 */
@RestController
@RequestMapping("/api/admin/upstream/workflow-node-ports")
public class UpstreamWorkflowPortController {

    /**
     * 读取共享端口声明。
     *
     * @return 内置节点的类型化端口
     */
    @GetMapping
    public Result<List<Contract>> list() {
        return ResultUtils.success(UpstreamWorkflowPorts.catalog());
    }
}
