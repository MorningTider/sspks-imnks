package com.morningtider.spk.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.repository.entity.DsmAcceptanceSourceDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存每个套件的限时验收来源。
 */
@Mapper
public interface DsmAcceptanceSourceMapper
    extends BaseMapper<DsmAcceptanceSourceDo>
{
    /**
     * 生成新地址，写入时复查产物仍可验收。
     *
     * @param source 新验收地址及产物
     * @return 替换成功时为一
     */
    int replaceSource(DsmAcceptanceSourceDo source);

    /**
     * 在原地址有效期内更新选中的安装包。
     *
     * @return 更新后的来源，地址已失效时返回空值
     */
    DsmAcceptanceSourceDo selectArtifact(@Param("packageId") String packageId,
        @Param("artifactId") String artifactId,
        @Param("now") long now);
}
