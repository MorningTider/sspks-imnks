package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildRecipeVersionDto;

/**
 * 管理台的共享构建配方版本。
 */
public record BuildRecipeVersionVo(String recipeKey,
    int version,
    String revisionId,
    String publishedBy,
    long publishedAt) {
    /**
     * 转换配方目录中的版本。
     *
     * @param version 配方版本
     * @return 管理台可读取的记录
     */
    public static BuildRecipeVersionVo from(BuildRecipeVersionDto version) {
        return new BuildRecipeVersionVo(version.recipeKey(),
            version.version(),
            version.revisionId(),
            version.publishedBy(),
            version.publishedAt());
    }
}
