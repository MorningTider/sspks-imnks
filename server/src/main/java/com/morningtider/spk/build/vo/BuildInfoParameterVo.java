package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildInfoParameterDto;

/**
 * 打包编辑器的 INFO 字段提示。
 */
public record BuildInfoParameterVo(String key,
    String label,
    String description,
    String example,
    String category) {
    /**
     * 转换参数字典中的单个字段。
     *
     * @param parameter 参数说明
     * @return 编辑器展示的字段提示
     */
    public static BuildInfoParameterVo from(BuildInfoParameterDto parameter) {
        return new BuildInfoParameterVo(parameter.key(),
            parameter.label(),
            parameter.description(),
            parameter.example(),
            parameter.category());
    }
}
