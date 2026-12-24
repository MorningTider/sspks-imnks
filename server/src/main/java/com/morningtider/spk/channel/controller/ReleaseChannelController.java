package com.morningtider.spk.channel.controller;

import com.morningtider.spk.channel.service.ReleaseChannelService;
import com.morningtider.spk.channel.vo.ReleaseChannelRequest;
import com.morningtider.spk.channel.vo.ReleaseChannelVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工作台私有分批供源管理，仅管理员可访问。
 */
@RestController
@RequestMapping("/api/admin/release-channels")
public class ReleaseChannelController {

    @Resource
    private ReleaseChannelService channels;

    /**
     * 查询指定套件的全部订阅。
     *
     * @param packageId 套件标识
     * @return 各设备订阅现状
     */
    @GetMapping
    public Result<List<ReleaseChannelVo.Pin>> list(@RequestParam @Pattern(regexp = "[a-zA-Z0-9_.-]{1,128}") String packageId) {
        return ResultUtils.success(channels
                .list(packageId)
                .stream()
                .map(ReleaseChannelVo.Pin::from)
                .toList());
    }

    /**
     * 预览更新目标。
     *
     * @param body 发布范围和动作
     * @param actor 登录管理员
     * @return 每台设备的变化
     */
    @PostMapping("/preview")
    public Result<ReleaseChannelVo> preview(@Valid @RequestBody ReleaseChannelRequest body,
        Principal actor) {
        return ResultUtils.success(ReleaseChannelVo.from(channels.preview(body.input(), actor.getName())));
    }

    /**
     * 应用匹配的预览。
     *
     * @param body 带摘要的发布请求
     * @param actor 登录管理员
     * @return 已应用结果
     */
    @PostMapping("/apply")
    public Result<ReleaseChannelVo> apply(@Valid @RequestBody ReleaseChannelRequest body,
        Principal actor) {
        return ResultUtils.success(ReleaseChannelVo.from(channels.apply(body.input(), actor.getName())));
    }
}
