package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 不可变的上游资源修订。 */
@Data
@TableName("spk_upstream_resource_revisions")
public class UpstreamResourceDo {

    @TableId
    private String id;

    private String resourceId;
    private int revision;
    private String name;
    private String type;
    private String locationJson;
    private boolean archived;
    private long updatedAt;

    @TableField(exist = false)
    private String seriesId;

    @TableField(exist = false)
    private Long checkedAt;

    @TableField(exist = false)
    private String checkError;
}
