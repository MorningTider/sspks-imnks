package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员构建环境与工具版本匹配。 */
@RestController
@RequestMapping("/api/admin/toolchains")
public class ToolchainController {

    @Resource
    private ToolchainCatalog catalog;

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
     * @return 匹配的镜像摘要和工具版本
     */
    @PostMapping("/resolve")
    public Result<ToolchainCatalog.Resolution> resolve(@RequestBody ToolchainCatalog.Query query) {
        return ResultUtils.success(catalog.resolve(query));
    }
}
