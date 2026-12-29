package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.vo.DependencySourcesVo;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台管理员按语言生态选择并排序依赖源。
 */
@RestController
@RequestMapping("/api/admin/platform/settings/dependency-sources")
public class DependencySourcesController {

    @Resource
    private DependencySourcesService sources;

    /**
     * 当前策略及部署批准的来源和代理。
     *
     * @return 管理页面数据
     */
    @GetMapping
    public Result<DependencySourcesVo> read() {
        return ResultUtils.success(DependencySourcesVo.from(sources.read()));
    }

    /**
     * 保存依赖下载顺序，后续领取任务生效。
     *
     * @param request 有序的来源和代理标识
     * @param principal 当前管理员
     * @return 已保存策略与授权目录
     */
    @PutMapping
    public Result<DependencySourcesVo> save(@RequestBody DependencySourcesVo.Request request,
        Principal principal) {
        return ResultUtils.success(DependencySourcesVo.from(sources.save(new DependencySources(request.revision(),
                        request.catalog(),
                        request.groups()),
                    principal.getName())));
    }
}
