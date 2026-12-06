package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.build.vo.BuildScriptSyntaxVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 为工作台代码编辑器提供语法检查。
 */
@RestController
@RequestMapping("/api/admin/build/script-validation")
public class BuildScriptSyntaxController {

    @Resource
    private BuildScriptSyntaxService syntax;

    /**
     * 检查源代码，返回错误位置。
     *
     * @param request 执行环境及源码
     * @return 静态检查结果
     */
    @PostMapping
    public Result<BuildScriptSyntaxVo> check(@RequestBody BuildScriptSyntaxVo.Request request) {
        return ResultUtils.success(BuildScriptSyntaxVo.from(syntax.check(request.runtime(), request.code())));
    }
}
