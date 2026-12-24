package com.morningtider.spk.artifact.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 针对具体安装包字节记录的实机验证结果。设备证据单独持久化。
 */
@Data
@TableName("spk_runtime_checks")
public class SpkRuntimeCheckDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String artifactId;
    private String sha256;
    private String firmware;
    private String result;
    private String notes;
    private String actor;
    private String checkedAt;

    @TableField(exist = false)
    private SpkRuntimeCheckTargetDo target;
}
