package com.morningtider.spk.acceptance.controller;

import com.morningtider.spk.acceptance.service.AcceptanceAdminService;
import com.morningtider.spk.acceptance.vo.AcceptanceTaskVo;
import com.morningtider.spk.acceptance.vo.AcceptanceTaskVo.Authorization;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员查看证据、单次授权及停止任务。外部请求不能创建任务或提交验收结论。
 */
@RestController
@RequestMapping("/api/admin/acceptance")
public class AcceptanceController {

    @Resource
    private AcceptanceAdminService service;

    /**
     * 查询最近或指定运行的任务。
     *
     * @param runId 可选运行
     * @return 公开明细
     */
    @GetMapping
    public Result<List<AcceptanceTaskVo>> list(@RequestParam(required = false) String runId) {
        return ResultUtils.success(service.recent(runId).stream().map(AcceptanceTaskVo::from).toList());
    }

    /**
     * 对一台测试设备授予一次操作权限。
     *
     * @param id 任务标识
     * @param request 认证和确认参数
     * @param actor 当前账号
     * @return 最新状态
     */
    @PostMapping("/{id}/authorize")
    public Result<AcceptanceTaskVo> authorize(@PathVariable String id,
        @RequestBody Authorization request,
        Principal actor) {
        return ResultUtils.success(AcceptanceTaskVo.from(service.authorize(id,
                    actor.getName(),
                    request.password(),
                    request.revision(),
                    request.host(),
                    request.sha256())));
    }

    /**
     * 撤销本次验收剩余操作。
     *
     * @param id 任务标识
     * @return 当前状态
     */
    @PostMapping("/{id}/cancel")
    public Result<AcceptanceTaskVo> cancel(@PathVariable String id) {
        return ResultUtils.success(AcceptanceTaskVo.from(service.stop(id)));
    }
}
