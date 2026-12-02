package com.morningtider.spk.source.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 保存可复用的第三方套件源地址和 DSM 版本。
 */
@Data
@TableName("spk_external_sources")
public class ExternalSourceConfigDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String name;
    private String url;
    private String firmware;
}
