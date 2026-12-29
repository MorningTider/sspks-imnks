package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.entity.ToolchainMirrorDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 控制端保存目录选择与独立的公开镜像站登记记录。 */
@Mapper
public interface ToolchainOriginMapper {
    /** 当前源标识，未配置时由部署决定。 */
    String selected();

    /** 原子替换来源，并记录操作者。 */
    void choose(@Param("selection") String selection,
        @Param("actor") String actor,
        @Param("now") long now);

    /** 列出平台管理的候选站点。 */
    List<ToolchainMirrorDo> entries();

    /** 按标识定位候选站点。 */
    ToolchainMirrorDo entry(@Param("id") String id);

    /** 在同一条语句中校验修订并切换，防止检查期间站点被替换。 */
    int activate(@Param("id") String id,
        @Param("revision") long revision,
        @Param("actor") String actor,
        @Param("now") long now);

    /** 按旧修订保存未启用的站点。 */
    int save(@Param("row") ToolchainMirrorDo row,
        @Param("previous") long previous,
        @Param("actor") String actor,
        @Param("now") long now);

    /** 启用中或修订变化后禁止移除。 */
    int remove(@Param("id") String id, @Param("revision") long revision);
}
