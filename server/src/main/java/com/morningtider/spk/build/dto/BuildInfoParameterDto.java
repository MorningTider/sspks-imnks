package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildInfoParameterDo;

/**
 * 打包时可查阅的 INFO 参数说明。
 */
public record BuildInfoParameterDto(String key,
    String label,
    String description,
    String example,
    String category) {
    /**
     * 提取参数说明，排序序号仅在查询时使用。
     *
     * @param parameter 字典记录
     * @return 可展示的字段说明
     */
    public static BuildInfoParameterDto from(BuildInfoParameterDo parameter) {
        return new BuildInfoParameterDto(parameter.getParameterKey(),
            parameter.getLabel(),
            parameter.getDescription(),
            parameter.getExample(),
            parameter.getCategory());
    }
}
