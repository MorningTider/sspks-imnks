package com.morningtider.spk.artifact.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 一次进入文件传输的安装包下载请求。
 */
@Data
@TableName("spk_downloads")
public class SpkDownloadDo {

    @TableId
    private String id;

    private String artifactId;
    private long requestedAt;
}
