package com.morningtider.spk.artifact.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 同一个套件的所有版本共用的分类。
 */
@Data
@TableName("spk_package_categories")
public class SpkPackageCategoryDo {

    @TableId
    private String packageId;

    private String category;
}
