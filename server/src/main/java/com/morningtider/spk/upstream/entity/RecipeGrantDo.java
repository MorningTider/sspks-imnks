package com.morningtider.spk.upstream.entity;

/**
 * 固定来源修订和接入范围的授权记录。
 */
public record RecipeGrantDo(String id,
    String recipeKey,
    int version,
    String sourceId,
    String sourceRepository,
    String targetId,
    String targetRepository,
    String actor,
    long grantedAt) {}
