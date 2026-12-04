package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 项目独立的上游检测周期和下次可检测时间。
 */
@Data
@TableName("upstream_schedules")
public class UpstreamScheduleDo {

    @TableId
    private String projectId;

    private int intervalMinutes;
    private long nextCheckAt;
}
