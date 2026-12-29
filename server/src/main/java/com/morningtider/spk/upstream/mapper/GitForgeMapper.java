package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 部署授权之外的来源永不参与协议选择。 */
@Mapper
public interface GitForgeMapper {
    /** 查找已保存的协议覆盖项。 */
    ForgeOriginDto read(@Param("origin") String origin);
    /** 按预期版本新增或更新来源协议。 */
    int save(@Param("input") ForgeOriginDto input);
}
