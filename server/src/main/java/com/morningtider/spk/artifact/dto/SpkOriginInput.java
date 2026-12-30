package com.morningtider.spk.artifact.dto;

/**
 * 仅由服务端实际接收文件的入口构造。工作流复用已有制品时不创建来源证据。
 */
public record SpkOriginInput(String kind,
    String trigger,
    String projectId,
    String runId,
    String taskId,
    String reference) {
    /**
     * 记录管理员从安装包页面直接上传的 SPK。第三方目录上传使用独立来源。
     *
     * @param actor 上传人
     * @return 本地上传来源
     */
    public static SpkOriginInput manual(String actor) {
        return new SpkOriginInput("MANUAL", "MANUAL", null, null, null, actor);
    }

    /**
     * 从已核验租约的任务解析真实的流水线关联。
     *
     * @param taskId 构建任务标识
     * @return 回传来源
     */
    public static SpkOriginInput build(String taskId) {
        return new SpkOriginInput("BUILD", null, null, null, taskId, null);
    }

    /**
     * 记录上游成品，来源主机或发行附件名称不包含鉴权参数。
     *
     * @param projectId 上游项目
     * @param runId 流水线运行标识，可为空
     * @param reference 无凭证的来源说明
     * @return 上游成品来源
     */
    public static SpkOriginInput upstream(String projectId,
        String runId,
        String reference) {
        return new SpkOriginInput("UPSTREAM",
            "MANUAL",
            projectId,
            runId,
            null,
            reference);
    }

    /**
     * 区分远程目录手工导入、定时导入和流水线导入。
     *
     * @param runId 流水线运行标识，可为空
     * @param scheduled 是否由目录调度器发起
     * @param reference 目录标识或下载主机
     * @return 第三方来源
     */
    public static SpkOriginInput external(String runId,
        boolean scheduled,
        String reference) {
        return new SpkOriginInput("EXTERNAL",
            scheduled ? "CRON" : "MANUAL",
            null,
            runId,
            null,
            reference);
    }
}
