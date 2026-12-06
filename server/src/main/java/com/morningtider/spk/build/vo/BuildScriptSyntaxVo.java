package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildScriptSyntaxDto;

/**
 * 管理台的代码检查请求和结果。
 */
public record BuildScriptSyntaxVo(boolean valid,
    Integer line,
    Integer column,
    String message) {
    public record Request(String runtime, String code) {}

    /**
     * 转换代码检查结果。
     *
     * @param result 服务层检查结果
     * @return 编辑器定位信息
     */
    public static BuildScriptSyntaxVo from(BuildScriptSyntaxDto result) {
        return new BuildScriptSyntaxVo(result.valid(),
            result.line(),
            result.column(),
            result.message());
    }
}
