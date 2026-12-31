package com.morningtider.spk.upstream.dto;

import com.morningtider.spk.build.dto.BuildRecipeVersionDto;
import java.util.List;

/**
 * 当前项目能授予或接收的完整配方。授权只覆盖所选版本。
 */
public record RecipeGrantDto(List<BuildRecipeVersionDto> versions,
    List<Grant> issued,
    List<Grant> received) {
    /** 展示已固定的来源和目标，便于管理员核对范围。 */
    public record Grant(String id,
        String recipeKey,
        int version,
        String sourceId,
        String sourceRepository,
        String targetId,
        String targetRepository,
        String actor,
        long grantedAt) {}

    /** 只能选择具体项目，或显式授权同一个 HTTPS 组织。 */
    public record Request(String recipeKey,
        int version,
        String targetId,
        boolean organization) {}
}
