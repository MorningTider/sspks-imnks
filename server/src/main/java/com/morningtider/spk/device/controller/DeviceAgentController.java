package com.morningtider.spk.device.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.device.config.DeviceAgentSecurity;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.vo.DeviceAgentKeyRequest;
import com.morningtider.spk.device.vo.DeviceAgentReportRequest;
import jakarta.annotation.Resource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设备侧单向通信。所有请求的身份摘要来自独立的安全过滤链，响应没有任务或指令。
 */
@RestController
@RequestMapping(path = "/api/device-agent/{id}",
    consumes = MediaType.APPLICATION_JSON_VALUE)
public class DeviceAgentController {

    @Resource
    private DeviceAgentService agents;

    /**
     * 绑定本机凭证。
     *
     * @param id 设备标识
     * @param proof 已验证的配对码摘要
     * @param request 本机令牌摘要
     * @return 绑定结果
     */
    @PostMapping("/pair")
    public Result<Void> pair(@PathVariable String id,
        @RequestAttribute(DeviceAgentSecurity.PROOF) String proof,
        @RequestBody DeviceAgentKeyRequest request) {
        agents.pair(id, proof, request.nextDigest());
        return ResultUtils.success();
    }

    /**
     * 以旧令牌换用新令牌。
     *
     * @param id 设备标识
     * @param proof 已验证的当前令牌摘要
     * @param request 新令牌摘要
     * @return 轮换结果
     */
    @PostMapping("/rotate")
    public Result<Void> rotate(@PathVariable String id,
        @RequestAttribute(DeviceAgentSecurity.PROOF) String proof,
        @RequestBody DeviceAgentKeyRequest request) {
        agents.rotate(id, proof, request.nextDigest());
        return ResultUtils.success();
    }

    /**
     * 接收本机心跳和可选清单。
     *
     * @param id 设备标识
     * @param proof 已验证的当前令牌摘要
     * @param request 只读采集结果
     * @return 上报结果
     */
    @PostMapping("/report")
    public Result<Void> report(@PathVariable String id,
        @RequestAttribute(DeviceAgentSecurity.PROOF) String proof,
        @RequestBody DeviceAgentReportRequest request) {
        agents.report(id,
            proof,
            request.capabilities(),
            request.capturedAt(),
            request.inventory());
        return ResultUtils.success();
    }
}
