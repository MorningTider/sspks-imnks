package com.morningtider.spk.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.repository.entity.SpkCatalogCreditDo;
import org.apache.ibatis.annotations.Mapper;

/** 套件目录署名的持久化操作。 */
@Mapper
public interface SpkCatalogCreditMapper extends BaseMapper<SpkCatalogCreditDo> {
    /** 原子保存此版本的目录署名。 */
    void saveCredit(SpkCatalogCreditDo credit);
}
