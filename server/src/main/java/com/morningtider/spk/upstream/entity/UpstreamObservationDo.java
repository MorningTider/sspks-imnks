package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 上一次成功查询的候选版本及对应的查询配置。
 */
@Data
@TableName("upstream_observations")
public class UpstreamObservationDo {

    @TableId
    private String id;

    private String configuration;
    private String source;
    private String refName;
    private String commitSha;
    private String checkedAt;
}
