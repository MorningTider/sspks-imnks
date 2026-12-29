package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import com.morningtider.spk.upstream.vo.ForgeOriginVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理已授权 Git 来源的公开发行协议。 */
@RestController
@RequestMapping("/api/admin/upstream/forges")
public class GitForgeController {

    @Resource
    private GitForgeCatalog catalog;

    /** 查询当前允许的来源及使用中的协议。 */
    @GetMapping
    public Result<List<ForgeOriginVo>> origins() {
        return ResultUtils.success(catalog.origins().stream().map(ForgeOriginVo::from).toList());
    }

    /** 按修订号变更协议，不能增加部署授权。 */
    @PutMapping
    public Result<ForgeOriginVo> update(@Valid @RequestBody ForgeOriginVo request) {
        return ResultUtils.success(ForgeOriginVo.from(catalog.update(new ForgeOriginDto(request.origin(),
                        request.provider(),
                        request.revision()))));
    }
}
