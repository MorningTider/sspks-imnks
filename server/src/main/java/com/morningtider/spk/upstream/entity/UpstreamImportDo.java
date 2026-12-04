package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * GitHub 正式发行版附件与已导入 SPK 的来源记录。
 */
@Data
@TableName("upstream_imports")
public class UpstreamImportDo {

    @TableId
    private String id;

    private String projectId;
    private String artifactId;
    private String releaseTag;
    private String commitSha;
    private String assetName;
    private String downloadUrl;
    private String sha256;
    private String importedAt;
}
