package com.morningtider.spk.repository.dto;

import java.util.List;

/**
 * DSM 7 套件目录使用的标准分类，排除专题合集。
 *
 * @param id 目录协议标识
 * @param name 工作台显示名称
 */
public record DsmCategoryDto(String id, String name) {
    public static final List<DsmCategoryDto> OPTIONS = List.of(new DsmCategoryDto("backup", "备份"),
        new DsmCategoryDto("multimedia", "多媒体"),
        new DsmCategoryDto("business", "商业"),
        new DsmCategoryDto("security", "安全性"),
        new DsmCategoryDto("productivity", "工作效率"),
        new DsmCategoryDto("devtools", "开发工具"),
        new DsmCategoryDto("management_tools", "管理"),
        new DsmCategoryDto("utilities", "实用工具"));
}
