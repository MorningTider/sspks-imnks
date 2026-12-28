package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.WorkerPoolService;
import com.morningtider.spk.build.vo.WorkerPoolVo;
import com.morningtider.spk.build.vo.WorkerPoolVo.Settings;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员在线调整主机的执行实例。 */
@RestController
@RequestMapping("/api/admin/builds/worker-pools")
public class WorkerPoolController {

    @Resource
    private WorkerPoolService pools;

    /** 查询每台主机的期望实例、实测进程和近期操作。 */
    @GetMapping
    public Result<List<WorkerPoolVo>> list() {
        return ResultUtils.success(pools.list().stream().map(WorkerPoolVo::from).toList());
    }

    /** 保存策略，下一次主机同步执行。 */
    @PutMapping("/{pool}")
    public Result<Settings> save(@PathVariable String pool,
        @Valid @RequestBody Settings policy,
        Principal principal) {
        return ResultUtils.success(Settings.from(pools.save(pool, policy.dto(), principal.getName())));
    }
}
