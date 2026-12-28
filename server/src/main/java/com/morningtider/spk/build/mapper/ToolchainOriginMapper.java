package com.morningtider.spk.build.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 控制端保存经过部署授权的目录选择。 */
@Mapper
public interface ToolchainOriginMapper {
    /** 当前源标识，未配置时由部署决定。 */
    String selected();

    /** 原子替换来源，并记录操作者。 */
    void choose(@Param("selection") String selection,
        @Param("actor") String actor,
        @Param("now") long now);
}
