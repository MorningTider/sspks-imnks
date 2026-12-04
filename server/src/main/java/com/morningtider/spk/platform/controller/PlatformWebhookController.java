package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.PlatformWebhookChannelDto;
import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;
import com.morningtider.spk.platform.service.PlatformWebhookChannelService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.platform.vo.PlatformWebhookChannelRequest;
import com.morningtider.spk.platform.vo.PlatformWebhookChannelVo;
import com.morningtider.spk.platform.vo.PlatformWebhookStatusVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台查询 Webhook 运行状态的接口。
 */
@RestController
@RequestMapping("/api/admin/platform/webhook")
public class PlatformWebhookController {

    @Resource
    private PlatformWebhookService webhook;

    @Resource
    private PlatformWebhookChannelService channels;

    /**
     * 查询当前 Webhook 订阅和近期投递。
     *
     * @param channel 选中的通道，可为空表示部署配置
     * @return 不含接收方地址和令牌的状态摘要
     */
    @GetMapping
    public Result<PlatformWebhookStatusVo> status(@RequestParam(required = false) String channel) {
        PlatformWebhookStatusDto current =
            channel == null ? webhook.status() : webhook.status(channel);
        return ResultUtils.success(new PlatformWebhookStatusVo(current.enabled(),
                current.categories(),
                current
                    .deliveries()
                    .stream()
                    .map(row ->
                        new PlatformWebhookStatusVo.Delivery(row.eventId(),
                            row.category(),
                            row.state(),
                            row.attempts(),
                            row.lastStatus(),
                            row.nextAttempt(),
                            row.occurredAt()))
                    .toList()));
    }

    /**
     * 返回管理台配置的通道。
     *
     * @return 通道配置列表
     */
    @GetMapping("/channels")
    public Result<List<PlatformWebhookChannelVo>> listChannels() {
        return ResultUtils.success(channels.list().stream().map(this::toChannel).toList());
    }

    /**
     * 新建 Webhook 通道。
     *
     * @param request 通道字段
     * @return 保存结果
     */
    @PostMapping("/channels")
    public Result<PlatformWebhookChannelVo> create(@RequestBody PlatformWebhookChannelRequest request) {
        return save(null, request);
    }

    /**
     * 更改通道及其启用状态。
     *
     * @param id 通道标识
     * @param request 通道字段
     * @return 保存结果
     */
    @PutMapping("/channels/{id}")
    public Result<PlatformWebhookChannelVo> update(@PathVariable String id,
        @RequestBody PlatformWebhookChannelRequest request) {
        return save(id, request);
    }

    private Result<PlatformWebhookChannelVo> save(String id,
        PlatformWebhookChannelRequest request) {
        PlatformWebhookChannelDto input = new PlatformWebhookChannelDto(id,
            request.name(),
            request.url(),
            request.categories(),
            request.enabled(),
            false);
        return ResultUtils.success(toChannel(channels.save(id, input, request.token())));
    }

    private PlatformWebhookChannelVo toChannel(PlatformWebhookChannelDto channel) {
        return new PlatformWebhookChannelVo(channel.id(),
            channel.name(),
            channel.url(),
            channel.categories(),
            channel.enabled(),
            channel.hasToken());
    }
}
