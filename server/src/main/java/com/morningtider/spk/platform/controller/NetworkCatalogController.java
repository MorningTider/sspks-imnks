package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import com.morningtider.spk.platform.vo.NetworkCatalogVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅供管理员维护仓库、镜像站和无凭据代理。
 */
@RestController
@RequestMapping("/api/admin/platform/settings/network/catalog")
public class NetworkCatalogController {

    @Resource
    private NetworkCatalogService service;

    /**
     * 查看部署初始值或已接管的网络授权。
     *
     * @return 当前配置
     */
    @GetMapping
    public Result<NetworkCatalogVo> read() {
        return ResultUtils.success(NetworkCatalogVo.from(service.read()));
    }

    /**
     * 校验并替换同一修订的完整授权清单。
     *
     * @param request 待保存的完整清单
     * @param principal 当前管理员
     * @return 已递增的修订
     */
    @PutMapping
    public Result<NetworkCatalogVo> save(@Valid @RequestBody NetworkCatalogVo request,
        Principal principal) {
        return ResultUtils.success(NetworkCatalogVo.from(service.save(request.catalog(), principal.getName())));
    }
}
