package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.build.vo.BuildRecipeVersionVo;
import com.morningtider.spk.upstream.dto.RecipeGrantDto;
import com.morningtider.spk.upstream.dto.RecipeGrantDto.Grant;
import java.util.List;

/**
 * 可用于发出授权的版本、已授权目标，以及当前可用的完整配方。
 */
public record RecipeGrantVo(List<BuildRecipeVersionVo> versions,
    List<Grant> issued,
    List<Grant> received) {
    /**
     * 转换项目范围内的配方目录。
     *
     * @param dto 项目可用授权
     * @return 管理台授权视图
     */
    public static RecipeGrantVo from(RecipeGrantDto dto) {
        return new RecipeGrantVo(dto.versions().stream().map(BuildRecipeVersionVo::from).toList(),
            dto.issued(),
            dto.received());
    }
}
