package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildScriptSyntaxDto;

/**
 * 只解析待保存的脚本，返回编辑器所需的错误位置。
 */
public interface BuildScriptSyntaxService {
    /**
     * 检查代码或 package.json 脚本名。
     *
     * @param runtime 执行环境
     * @param code 待检查的文本
     * @return 语法检查结果
     */
    public BuildScriptSyntaxDto check(String runtime, String code);

    /**
     * 拒绝语法无效的代码配置。
     *
     * @param runtime 执行环境
     * @param code 待检查的文本
     */
    public void requireValid(String runtime, String code);
}
