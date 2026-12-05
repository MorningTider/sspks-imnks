package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.entity.BuildRecipeVersionDo;

/**
 * 可供不同项目复用的一份已发布构建配方。
 */
public record BuildRecipeVersionDto(String recipeKey,
    int version,
    String revisionId,
    String publishedBy,
    long publishedAt) {
    /**
     * 转换配方发布记录。
     *
     * @param version 配方发布记录
     * @return 已发布的配方版本
     */
    public static BuildRecipeVersionDto from(BuildRecipeVersionDo version) {
        return new BuildRecipeVersionDto(version.recipeKey(),
            version.version(),
            version.revisionId(),
            version.publishedBy(),
            version.publishedAt());
    }
}
