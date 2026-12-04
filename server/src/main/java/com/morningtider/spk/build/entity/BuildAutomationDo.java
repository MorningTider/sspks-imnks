package com.morningtider.spk.build.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 项目的自动构建选择及下次 SPK 修订号。
 */
@Data
@TableName("spk_build_automation")
public class BuildAutomationDo {

    @TableId(type = IdType.INPUT)
    private String projectId;

    private String pipelineRevisionId;
    private String versionBase;
    private long nextRevision;
    private boolean enabled;
}
