package com.morningtider.spk.repository.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.repository.dto.RetentionPolicyDto;
import com.morningtider.spk.repository.dto.RetentionRunDto;
import com.morningtider.spk.repository.service.RepositoryRetentionService;
import com.morningtider.spk.repository.vo.RepositoryRetentionVo;
import com.morningtider.spk.repository.vo.RepositoryRetentionVo.PreviewVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅限管理员查看、预览、配置及执行已发布安装包的清理。
 */
@RestController
@RequestMapping("/api/admin/repository/retention")
public class RepositoryRetentionController {

    private static final String PACKAGE_ID = "[A-Za-z0-9_.-]{1,128}";

    @Resource
    private RepositoryRetentionService retention;

    /**
     * 查询策略和最近一次清理结果。
     *
     * @param packageId 套件标识
     * @return 策略与执行摘要
     */
    @GetMapping
    public Result<RepositoryRetentionVo> status(@RequestParam @Pattern(regexp = PACKAGE_ID) String packageId) {
        return ResultUtils.success(RepositoryRetentionVo.from(retention.status(packageId)));
    }

    /**
     * 保存清理策略，等待下一个调度时刻。
     *
     * @param packageId 套件标识
     * @param policy 管理员填写的策略
     * @param principal 当前管理员身份
     * @return 已保存的策略与执行摘要
     */
    @PutMapping
    public Result<RepositoryRetentionVo> save(@RequestParam @Pattern(regexp = PACKAGE_ID) String packageId,
        @RequestBody @Valid RetentionPolicyDto policy,
        Principal principal) {
        return ResultUtils.success(RepositoryRetentionVo.from(retention.save(packageId, policy, principal.getName())));
    }

    /**
     * 按草拟策略预览，不保存策略或变更安装包。
     *
     * @param packageId 套件标识
     * @param policy 预览参数
     * @return 可清理总量及首批明细
     */
    @PostMapping("/preview")
    public Result<PreviewVo> preview(@RequestParam @Pattern(regexp = PACKAGE_ID) String packageId,
        @RequestBody @Valid RetentionPolicyDto policy) {
        return ResultUtils.success(PreviewVo.from(retention.preview(packageId, policy)));
    }

    /**
     * 按已启用的策略立即清理管理员确认的完整预览清单。
     *
     * @param packageId 套件标识
     * @param request 已确认的策略和安装包标识
     * @param principal 当前管理员身份
     * @return 清理后的策略与执行摘要
     */
    @PostMapping("/run")
    public Result<RepositoryRetentionVo> run(@RequestParam @Pattern(regexp = PACKAGE_ID) String packageId,
        @RequestBody @Valid RetentionRunDto request,
        Principal principal) {
        return ResultUtils.success(RepositoryRetentionVo.from(retention.runNow(packageId, request, principal.getName())));
    }
}
