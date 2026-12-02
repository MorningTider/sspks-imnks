package com.morningtider.spk.source.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.source.vo.ExternalSourceConfigVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员查询和保存第三方套件源配置的接口。
 */
@RestController
@RequestMapping("/api/admin/sources/configurations")
public class ExternalSourceConfigController {

    @Resource
    private ExternalSourceConfigService configs;

    /**
     * 查询已保存的套件源配置。
     *
     * @return 可选用的套件源
     */
    @GetMapping
    public Result<List<ExternalSourceConfigVo>> list() {
        return ResultUtils.success(configs.list().stream().map(this::toVo).toList());
    }

    /**
     * 新建套件源配置。
     *
     * @param request 套件源配置
     * @return 保存后的配置
     */
    @PostMapping
    public Result<ExternalSourceConfigVo> create(@RequestBody ExternalSourceConfigVo request) {
        return save(null, request);
    }

    /**
     * 更新套件源配置。
     *
     * @param id 套件源标识
     * @param request 更新内容
     * @return 保存后的配置
     */
    @PutMapping("/{id}")
    public Result<ExternalSourceConfigVo> update(@PathVariable String id,
        @RequestBody ExternalSourceConfigVo request) {
        return save(id, request);
    }

    private Result<ExternalSourceConfigVo> save(String id,
        ExternalSourceConfigVo request) {
        ExternalSourceConfigDto draft = new ExternalSourceConfigDto(id,
            request.name(),
            request.url(),
            request.firmware());
        return ResultUtils.success(toVo(configs.save(id, draft)));
    }

    private ExternalSourceConfigVo toVo(ExternalSourceConfigDto dto) {
        return new ExternalSourceConfigVo(dto.id(),
            dto.name(),
            dto.url(),
            dto.firmware());
    }
}
