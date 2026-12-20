package com.morningtider.spk.build.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * INFO 参数字典记录，字段名是唯一标识。
 */
@Data
@TableName("spk_build_info_parameters")
public class BuildInfoParameterDo {

    @TableId(type = IdType.INPUT)
    private String parameterKey;

    private String label;
    private String description;
    private String example;
    private String category;
    private int sortOrder;
}
