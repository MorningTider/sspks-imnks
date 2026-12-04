package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkPackageCategoryDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 持久化套件分类。
 */
@Mapper
public interface SpkPackageCategoryMapper
    extends BaseMapper<SpkPackageCategoryDo>
{
    /**
     * 新建或修改指定套件的分类。
     *
     * @param packageId 套件标识
     * @param category 分类名称
     */
    // prettier-ignore
    void saveCategory(@Param("packageId") String packageId
            , @Param("category") String category);
}
