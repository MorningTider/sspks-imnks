package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalReleaseRuleDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存第三方套件自动发布设置。
 */
@Mapper
public interface ExternalReleaseRuleMapper
    extends BaseMapper<ExternalReleaseRuleDo>
{
    /**
     * 保存验证目标，已同步产物可在变更目标后重新验证。
     *
     * @param ruleId 自动草稿规则标识
     * @param firmware 验证门槛使用的 DSM 构建号
     */
    void configure(@Param("ruleId") String ruleId,
        @Param("firmware") String firmware);
}
