package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 存入工作台节点库的可复用脚本节点。
 */
@Data
@TableName("upstream_workflow_node_templates")
public class UpstreamWorkflowNodeTemplateDo {

    @TableId
    private String id;

    private String name;
    private String image;
    private String workDirectory;
    private String command;

    @TableField(exist = false)
    private String runtime;

    @TableField(exist = false)
    private String contractJson;
}
