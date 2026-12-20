package com.morningtider.spk.repository.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 单个套件的公开版本保留策略与上次执行结果。
 */
@Data
@TableName("spk_package_retention")
public class RetentionPolicyDo {

    @TableId
    private String packageId;

    private boolean enabled;
    private int keepHistory;
    private int minimumAgeDays;
    private String dailyTime;
    private long revision;
    private String updatedBy;
    private Long nextRunAt;
    private String lastRunAt;
    private int lastDeleted;
    private int lastFailed;
}
