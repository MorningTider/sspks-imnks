package com.morningtider.spk.build.vo;

/**
 * 发布独立配方版本时选定的配方标识和来源修订。
 */
public record BuildRecipePublishRequest(String recipeKey,
    String projectId,
    String revisionId) {}
