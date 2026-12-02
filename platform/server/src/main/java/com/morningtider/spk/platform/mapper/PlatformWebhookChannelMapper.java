package com.morningtider.spk.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.platform.entity.PlatformWebhookChannelDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 管理 Webhook 通道配置。
 */
@Mapper
public interface PlatformWebhookChannelMapper
    extends BaseMapper<PlatformWebhookChannelDo> {}
