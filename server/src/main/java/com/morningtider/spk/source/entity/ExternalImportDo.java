package com.morningtider.spk.source.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 第三方目录与已导入安装包之间的来源记录。
 */
@Data
@TableName("spk_external_imports")
public class ExternalImportDo {

    @TableId
    private String id;

    private String artifactId;
    private String sourceUrl;
    private String md5;
    private String sha256;
    private long importedAt;
}
