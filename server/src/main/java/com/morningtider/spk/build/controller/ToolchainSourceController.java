package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.toolchain.MirrorCatalog;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.toolchain.TrustedToolImages;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.*;

/** 管理构建工具的版本来源，独立于下载镜像的节点配置。 */
@RestController
@RequestMapping("/api/admin/toolchains/mirrors")
public class ToolchainSourceController {

    @Resource
    private MirrorCatalog sources;

    @Resource
    private TrustedToolImages images;

    @Resource
    private ToolchainCatalog catalog;

    /** 当前使用的来源和候选项。 */
    @GetMapping
    public Result<MirrorCatalog.Options> list() {
        return ResultUtils.success(sources.options());
    }

    /** 通过公开元数据和小型镜像配置验证目录能力。 */
    @PostMapping("/test")
    public Result<MirrorCatalog.Report> test(@RequestBody MirrorCatalog.Probe request) {
        if (request.template() != null) catalog.requirePublic(request.template());
        return ResultUtils.success(sources.probe(request, images, null));
    }

    /** 切换到通过核验的授权源，或恢复官方来源。 */
    @PutMapping
    public Result<MirrorCatalog.Report> choose(@RequestBody MirrorCatalog.Probe request,
        Principal principal) {
        if (!"@official".equals(request.id()) && request.template() != null) catalog.requirePublic(request.template());
        return ResultUtils.success(sources.probe(request, images, principal.getName()));
    }
}
