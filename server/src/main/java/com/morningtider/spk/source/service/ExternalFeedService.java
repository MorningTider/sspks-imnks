package com.morningtider.spk.source.service;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.dto.ExternalFeedDto;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.dto.FeedProbeDto;

/**
 * 管理公开直连规则，在 DSM 请求目录时实时汇总适用来源。
 */
public interface ExternalFeedService {
    /** 读取单个来源的规则，未加入的源默认关闭。 */
    ExternalFeedDto settings(String id);

    /** 不保存规则，使用指定公开源测试映射。 */
    FeedProbeDto test(String id, ExternalFeedDto rule);

    /** 保存规则，校验当前来源绑定和管理员的公开直连确认。 */
    ExternalFeedDto save(String id,
        ExternalFeedDto settings,
        boolean confirmed);

    /**
     * 按当前固件聚合，忽略已由平台管理或保护的套件。
     *
     * @param firmware DS920+ 的 DSM 构建版本
     * @param language DSM 请求的界面语言
     * @return 实时选中的第三方条目和来源统计
     */
    default ExternalFeedResultDto resolve(String firmware, String language) {
        return resolve(firmware, language, DsmTarget.DEFAULT);
    }

    /**
     * 按请求设备读取实时目录。
     *
     * @param firmware 请求固件
     * @param language 语言
     * @param target 请求设备
     * @return 合并结果
     */
    ExternalFeedResultDto resolve(String firmware,
        String language,
        DsmTarget target);
}
