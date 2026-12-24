package com.morningtider.spk.diff.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.diff.service.ArtifactDiffService;
import com.morningtider.spk.diff.vo.ArtifactDiffVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工作台的安装包静态对比接口。
 */
@RestController
@RequestMapping("/api/admin/packages")
public class ArtifactDiffController {

    @Resource
    private ArtifactDiffService service;

    /**
     * 读取两个已验证的安装包差异。
     *
     * @param id 当前安装包标识
     * @param base 基准安装包标识
     * @return 文件变化、权限和声明差异
     */
    @GetMapping("/{id}/diff")
    public Result<ArtifactDiffVo> compare(@PathVariable String id,
        @RequestParam String base) {
        return ResultUtils.success(ArtifactDiffVo.from(service.compare(base, id)));
    }
}
