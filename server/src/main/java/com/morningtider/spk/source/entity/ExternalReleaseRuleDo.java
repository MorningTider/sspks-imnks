package com.morningtider.spk.source.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 第三方套件规则的实机验证目标与已同步产物。
 */
@Data
@TableName("spk_external_source_release_rules")
public class ExternalReleaseRuleDo {

    @TableId(type = IdType.INPUT)
    private String ruleId;

    private String firmware;
    private String artifactId;
}
