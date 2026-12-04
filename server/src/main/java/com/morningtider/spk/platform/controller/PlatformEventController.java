package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.PlatformEventReadDto;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.vo.PlatformEventReadRequest;
import com.morningtider.spk.platform.vo.PlatformEventVo;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
     * @param principal 当前管理员
     * @return 最近的事件
     */
    @GetMapping
    public Result<List<PlatformEventVo>> recent(@RequestParam(required = false) String category,
        Principal principal) {
        return ResultUtils.success(events
                .recent(category, principal.getName())
                .stream()
                .map(event ->
                    new PlatformEventVo(event.id(),
                        event.category(),
                        event.subject(),
                        event.outcome(),
                        event.errorCode(),
                        event.occurredAt(),
                        event.read()))
                .toList());
    }

    /**
     * 将管理员已查看的近期事件记为已读。
     *
     * @param category 当前分类，可为空
     * @param request 页面展示的事件
     * @param principal 当前管理员
     * @return 操作结果
     */
    @PostMapping("/read")
    public Result<Void> markRead(@RequestParam(required = false) String category,
        @RequestBody PlatformEventReadRequest request,
        Principal principal) {
        List<PlatformEventReadDto> selected =
            request.events() == null
                ? List.of()
                : request
                      .events()
                      .stream()
                      .filter(event -> event != null)
                      .limit(100)
                      .map(event ->
                          new PlatformEventReadDto(event.id(), event.category()))
                      .toList();
        events.markRead(category, principal.getName(), selected);
        return ResultUtils.success();
    }
}
