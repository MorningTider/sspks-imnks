package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.entity.ExternalDraftRuleDo;
import java.util.List;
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

    /**
     * 查询当前源下自动发布仍需的目标。
     *
     * @param id 套件源标识
     * @param legacy 旧版仅指定固件时使用的机型和架构
     * @return 当前地址对应的发布目标
     */
    List<ExternalCatalogTargetDto> publicationTargets(@Param("id") String id,
        @Param("legacy") DsmTarget legacy);
}
