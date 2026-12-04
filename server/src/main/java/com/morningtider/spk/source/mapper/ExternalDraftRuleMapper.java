package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalDraftRuleDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 存储第三方套件的自动草稿规则。
 */
@Mapper
public interface ExternalDraftRuleMapper
    extends BaseMapper<ExternalDraftRuleDo>
{
    /**
     * 保存管理员确认的套件规则。
     *
     * @param rule 自动草稿规则
     */
    void save(@Param("rule") ExternalDraftRuleDo rule);
}
