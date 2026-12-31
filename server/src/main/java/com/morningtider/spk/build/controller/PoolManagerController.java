package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.dto.WorkerPoolDto;
import com.morningtider.spk.build.dto.WorkerPoolDto.Report;
import com.morningtider.spk.build.dto.WorkerPoolMetrics;
import com.morningtider.spk.build.service.BuildImageLifecycleService;
import com.morningtider.spk.build.service.WorkerPoolService;
import com.morningtider.spk.build.vo.WorkerPoolVo.Plan;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.service.DeliveryHealthService;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 主机管理进程通过独立身份同步，不能以管理身份领取任务。 */
@RestController
@RequestMapping("/api/worker/builds/pool")
public class PoolManagerController {

    @Resource
    private DeliveryHealthService delivery;

    @Resource
    private WorkerPoolService pools;

    @Resource
    private BuildImageLifecycleService lifecycle;

    /** 空主机也会定期上报资源，返回平台决定的目标清单。 */
    @PostMapping
    public Result<Plan> reconcile(@RequestParam String hostId,
        @RequestParam String processes,
        @RequestParam String resources,
        @RequestParam State state,
        @RequestParam(required = false) Long freeBytes,
        @RequestParam(required = false) Long minimumFreeBytes,
        @RequestParam String hostArchitecture,
        @RequestParam String targetPlatform,
        @RequestParam int executionVersion,
        @RequestParam int buildSeconds,
        @RequestParam int clientGiB,
        @RequestParam int builderGiB,
        @RequestParam int pipelineSchemaVersion,
        @RequestParam boolean offlineImages,
        @RequestParam(defaultValue = "false") boolean pythonWheels,
        @RequestParam(required = false) String runtimeRevision,
        @RequestParam(required = false) String runtimeManifest,
        @RequestParam(required = false) String metrics,
        @RequestParam(required = false) String dockerInventory,
        @RequestParam(required = false) String dockerReclaimResult,
        Principal principal) {
        Check check = new Check(state,
            freeBytes,
            minimumFreeBytes,
            null,
            null,
            null,
            Resources.parse(resources));
        BuildCapacity capacity = new BuildCapacity(executionVersion,
            buildSeconds,
            clientGiB,
            builderGiB,
            null,
            false,
            hostArchitecture,
            targetPlatform);
        WorkerPoolDto.Plan plan = pools.reconcile(principal.getName(),
            new Report(hostId,
                processes,
                check,
                capacity,
                pipelineSchemaVersion,
                offlineImages,
                pythonWheels,
                WorkerPoolMetrics.parse(metrics)));
        delivery.observed(principal.getName(),
            runtimeRevision,
            runtimeManifest);
        return ResultUtils.success(new Plan(plan.enabled(),
                plan.cacheLimitMiB(),
                plan.cacheRetentionDays(),
                lifecycle.report(principal.getName(),
                    hostId,
                    dockerInventory,
                    dockerReclaimResult)));
    }

    /** 只能为当前主机已获准启动的身份注册，不回传明文或摘要。 */
    @PostMapping("/provision")
    public Result<Void> provision(@RequestParam String hostId,
        @RequestParam String name,
        @RequestParam String password,
        Principal principal) {
        pools.provision(principal.getName(), hostId, name, password);
        return ResultUtils.success();
    }
}
