package com.morningtider.spk.ai.service;

/**
 * 将上游版本说明整理为面向套件用户的中文更新日志。
 */
public interface AiChangelogService {
    /**
     * 按项目的 AI 服务顺序和预算，根据上游原文生成简短的中文纯文本摘要。
     *
     * @param projectId 用于选择服务和核算用量的项目标识，不发送给模型
     * @param releaseNotes 上游版本说明
     * @return 中文更新摘要，输入缺失、服务不可用、预算不足或生成失败时返回 null
     */
    String summarize(String projectId, String releaseNotes);
}
