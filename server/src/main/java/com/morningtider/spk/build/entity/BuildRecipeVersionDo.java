package com.morningtider.spk.build.entity;

/**
 * 配方目录中引用已审批流水线的发布记录。
 */
public record BuildRecipeVersionDo(String recipeKey,
    int version,
    String revisionId,
    String publishedBy,
    long publishedAt) {}
