package com.morningtider.spk.build.dto;

/**
 * 本次任务采用的上游更新说明。配方内的自定义说明只在组包时合并。
 *
 * @param text 上游原文、摘要或版本说明。无公开来源时为空，由组包任务按套件名和实际版本生成
 * @param appendCustom 是否保留已审批的自定义说明
 */
public record BuildChangelogDto(String text, boolean appendCustom) {}
