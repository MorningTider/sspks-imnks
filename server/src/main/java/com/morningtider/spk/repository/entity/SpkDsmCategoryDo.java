package com.morningtider.spk.repository.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 同一套件各版本共用的 DSM 目录分类。
 */
@Data
@TableName("spk_dsm_categories")
public class SpkDsmCategoryDo {

    @TableId
    private String packageId;

    private String categories;
}
