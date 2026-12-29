package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.ToolchainMirrorService;
import com.morningtider.spk.build.toolchain.MirrorCatalog;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.toolchain.TrustedToolImages;
import com.morningtider.spk.build.vo.ToolchainMirrorVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    @Resource
    private ToolchainMirrorService entries;

    /**
     * 保存平台镜像站，保留现有的目录选项。
     *
     * @param request 站点地址和修订
     * @param principal 当前管理员
     * @return 保存结果
     */
    @PutMapping("/entries")
    public Result<Void> save(@Valid @RequestBody ToolchainMirrorVo.Save request,
        Principal principal) {
        entries.save(request, principal.getName());
        return ResultUtils.success();
    }

    /**
     * 移除平台登记的候选。
     *
     * @param request 站点及修订
     * @return 移除结果
     */
    @PostMapping("/entries/remove")
    public Result<Void> remove(@Valid @RequestBody ToolchainMirrorVo.Remove request) {
        entries.remove(request);
        return ResultUtils.success();
    }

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
