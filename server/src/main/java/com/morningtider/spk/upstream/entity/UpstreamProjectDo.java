package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 可复用的上游仓库版本来源配置。
 */
@Data
@TableName("upstream_projects")
public class UpstreamProjectDo {

    @TableId
    private String id;

    private String name;
    private String repository;
    private String source;
    private String refName;
    private String fallbackBranch;
    private String packageDeveloper;
    private String packageDeveloperUrl;
    private String packagePublisher;
    private String packageIconPath;
    private String packageIconUpload;
}
