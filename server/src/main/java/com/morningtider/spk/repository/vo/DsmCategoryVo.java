package com.morningtider.spk.repository.vo;

/**
 * 工作台的 DSM 套件分类选项。
 *
 * @param id 分类标识
 * @param name 中文名称
 * @param selected 此套件是否已选该分类
 */
public record DsmCategoryVo(String id, String name, boolean selected) {}
