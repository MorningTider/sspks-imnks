package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.toolchain.ToolchainCacheSync;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理员构建环境与工具版本匹配。 */
@RestController
@RequestMapping("/api/admin/toolchains")
public class ToolchainController {

    @Resource
    private ToolchainCatalog catalog;

    @Resource
    private ToolchainCacheSync cache;

    /**
     * 查询当前出口匹配的工具链目录缓存。
     *
     * @return 缓存统计和同步状态
     */
    @GetMapping("/cache")
    public Result<ToolchainCacheSync.Status> cacheStatus() {
        return ResultUtils.success(cache.status());
    }

    /**
     * 请求后台更新缓存，不启动构建。
     *
     * @return 缓存统计和同步状态
     */
    @PostMapping("/cache/sync")
    public Result<ToolchainCacheSync.Status> synchronize() {
        return ResultUtils.success(cache.sync());
    }

    /**
     * 核对已启用的工具链和固定版本记录。
     * @return 近期修订的锁定记录
     */
    @GetMapping
    public Result<ToolchainCatalog.Overview> list() {
        return ResultUtils.success(catalog.overview());
    }

    /**
     * 解析工作目录的工具版本，不执行源码或写入修订。
     * @param query 工具约束和目标平台
     * @param refresh 是否重新联网核验
     * @return 匹配的镜像摘要和工具版本
     */
    @PostMapping("/resolve")
    public Result<ToolchainCatalog.Resolution> resolve(@RequestBody ToolchainCatalog.Query query,
        @RequestParam(defaultValue = "false") boolean refresh) {
        return ResultUtils.success(refresh ? catalog.resolve(query, true) : catalog.resolve(query));
    }
}
