package com.morningtider.spk.repository.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 单个安装包在公开目录中的补充署名。 */
@Data
@TableName("spk_catalog_credits")
public class SpkCatalogCreditDo {

    @TableId
    private String artifactId;

    private String developer;
    private String developerUrl;
    private String publisher;
}
