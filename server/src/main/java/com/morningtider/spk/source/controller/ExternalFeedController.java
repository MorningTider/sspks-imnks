package com.morningtider.spk.source.controller;

import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.ExternalFeedService;
import com.morningtider.spk.source.vo.ExternalFeedPreviewVo;
import com.morningtider.spk.source.vo.ExternalFeedVo;
import com.morningtider.spk.source.vo.FeedProbeVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理第三方目录的实时聚合规则，使用与 DSM 相同的来源选择逻辑进行预览。
 */
@RestController
@RequestMapping("/api/admin/sources/feeds")
public class ExternalFeedController {

    @Resource
    private ExternalFeedService feeds;

    /**
     * 查询单源规则。
     *
     * @param id 已保存的来源
     * @return 直连配置及规则修订号
     */
    @GetMapping("/{id}")
    public Result<ExternalFeedVo> read(@PathVariable String id) {
        return ResultUtils.success(ExternalFeedVo.from(feeds.settings(id)));
    }

    /**
     * 调整单个来源的实时可见范围。
     *
     * @param id 来源标识
     * @param rule 本次配置与公开确认
     * @return 更新后的规则
     */
    @PutMapping("/{id}")
    public Result<ExternalFeedVo> save(@PathVariable String id,
        @Valid @RequestBody ExternalFeedVo rule) {
        return ResultUtils.success(ExternalFeedVo.from(feeds.save(id, rule.toDto(), rule.confirmed())));
    }

    /**
     * 只读测试当前草稿，禁止触发入库和更新备用目录。
     *
     * @param id 已保存来源
     * @param rule 待测试规则
     * @return 解析与过滤结果
     */
    @PostMapping("/{id}/test")
    public Result<FeedProbeVo> test(@PathVariable String id,
        @Valid @RequestBody ExternalFeedVo rule) {
        return ResultUtils.success(FeedProbeVo.from(feeds.test(id, rule.toDto())));
    }

    /**
     * 实时预览指定固件的第三方目录，不发起 SPK 下载。
     *
     * @param firmware 固件版本和构建号
     * @param unique 机型标识，旧版工作台未传时沿用默认验收机型
     * @return 来源诊断与合并结果
     */
    @PostMapping("/preview")
    public Result<ExternalFeedPreviewVo> preview(@RequestParam @Pattern(regexp = "7[.][0-9]{1,3}-[0-9]{1,10}") String firmware,
        @RequestParam(required = false) String unique) {
        DsmTarget target =
            unique == null ? DsmTarget.DEFAULT : DsmTarget.fromUnique(unique);
        if (target == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_FEED_INVALID);
        }
        return ResultUtils.success(ExternalFeedPreviewVo.from(feeds.resolve(firmware, "chs", target)));
    }
}
