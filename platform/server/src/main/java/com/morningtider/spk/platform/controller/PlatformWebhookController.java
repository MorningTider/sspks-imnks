package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.platform.vo.PlatformWebhookStatusVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台查询 Webhook 运行状态的接口。
 */
@RestController
@RequestMapping("/api/admin/platform/webhook")
public class PlatformWebhookController {

    @Resource
    private PlatformWebhookService webhook;

    /**
     * 查询当前 Webhook 订阅和近期投递。
     *
     * @return 不含接收方地址和令牌的状态摘要
     */
    @GetMapping
    public Result<PlatformWebhookStatusVo> status() {
        PlatformWebhookStatusDto current = webhook.status();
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
}
