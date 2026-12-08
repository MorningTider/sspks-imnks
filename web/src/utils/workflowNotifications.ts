import type { WorkflowNotificationChannel } from "../api/upstreamWorkflow";

export const notificationLabels: Record<WorkflowNotificationChannel, string> = {
    WEBHOOK: "Webhook",
    EMAIL: "邮件（SMTP）",
    WECOM_APP: "企业微信应用",
    BOT: "企业微信群机器人",
    FEISHU: "飞书自定义机器人",
    SYNOLOGY_CHAT: "Synology Chat",
    TELEGRAM: "Telegram Bot",
    IYUU: "IYUU 爱语飞飞",
    WECHAT: "微信消息 · WxPusher",
};

export const recipientLabels: Partial<
    Record<WorkflowNotificationChannel, string>
> = {
    WECOM_APP: "企业微信成员 ID",
    EMAIL: "收件邮箱",
    TELEGRAM: "Chat ID 或 @频道名",
    WECHAT: "订阅者 UID",
};

export const workflowTemplateFields = {
    project: "流水线名称",
    status: "状态名称",
    version: "版本",
    node: "节点名称",
    message: "执行摘要",
    approver: "审批人",
    entry: "触发入口",
    trigger: "触发方式",
    artifact: "安装包 ID",
    runId: "运行 ID",
    time: "事件时间",
    url: "处理链接",
};

export const notificationTemplate =
    "{{project}} · {{status}}\n{{message}}\n{{url}}";
