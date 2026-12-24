package com.morningtider.spk.terminal.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 终端使用记录，排除 SSH 凭证、工作台密码、终端输入及输出。 */
@Data
@TableName("spk_terminal_audit")
public class TerminalAuditDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String deviceId;
    private String target;
    private String environment;
    private String actor;
    private long startedAt;
    private Long endedAt;
    private String outcome;
}
