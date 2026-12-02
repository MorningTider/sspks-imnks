package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.vo.PlatformEventVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台事件查询接口。
 */
@RestController
@RequestMapping("/api/admin/platform/events")
public class PlatformEventController {

    @Resource
    private PlatformEventService events;

    /**
     * 查询近期的检测、同步和发布事件。
     *
     * @param category 可选事件分类
     * @return 最近的事件
     */
    @GetMapping
    public Result<List<PlatformEventVo>> recent(@RequestParam(required = false) String category) {
        return ResultUtils.success(events
                .recent(category)
                .stream()
                .map(event ->
                    new PlatformEventVo(event.id(),
                        event.category(),
                        event.subject(),
                        event.outcome(),
                        event.errorCode(),
                        event.occurredAt()))
                .toList());
    }
}
