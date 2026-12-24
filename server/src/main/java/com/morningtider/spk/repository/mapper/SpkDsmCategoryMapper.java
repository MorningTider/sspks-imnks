package com.morningtider.spk.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.repository.entity.SpkDsmCategoryDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 持久化 DSM 套件分类。
 */
@Mapper
public interface SpkDsmCategoryMapper extends BaseMapper<SpkDsmCategoryDo> {
    /**
     * 原子替换指定套件的全部分类。
     *
     * @param row 套件标识和已校验的分类
     */
    void saveCategories(SpkDsmCategoryDo row);
}
