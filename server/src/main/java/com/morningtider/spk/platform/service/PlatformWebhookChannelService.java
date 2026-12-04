package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.PlatformWebhookChannelDto;
import com.morningtider.spk.platform.entity.PlatformWebhookChannelDo;
import java.net.URI;
import java.util.List;

/**
 * 管理可向受信主机发送通知的渠道。
 */
public interface PlatformWebhookChannelService {
    /** @return 已配置的通道 */
    List<PlatformWebhookChannelDto> list();

    /**
     * 新建或修改通道。
     *
     * @param id 通道标识，新建时为空
     * @param input 通道字段
     * @param token 待替换的令牌，空字符串清除
     * @return 已保存的通道
     */
    PlatformWebhookChannelDto save(String id,
        PlatformWebhookChannelDto input,
        String token);

    /** @return 已启用的通道 */
    List<PlatformWebhookChannelDo> enabled();

    /**
     * 查询指定通道。
     *
     * @param id 通道标识
     * @return 通道记录
     */
    PlatformWebhookChannelDo find(String id);

    /**
     * 校验地址且确认主机仍在允许列表中。
     *
     * @param address 接收方地址
     * @return 已校验地址
     */
    URI requireDestination(String address);

    /**
     * 解密投递使用的令牌。
     *
     * @param channel 通道记录
     * @return 令牌或空字符串
     */
    String token(PlatformWebhookChannelDo channel);
}
