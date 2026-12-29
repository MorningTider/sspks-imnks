package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.artifact.vo.BindingDetailVo;
import com.morningtider.spk.artifact.vo.TrustedBindingVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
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
 * 供管理员区分部署强制检查与可编辑项目策略。
 */
@RestController
@RequestMapping("/api/admin/verification-bindings")
public class TrustedBindingController {

    @Resource
    private TrustedBindingService bindings;

    /**
     * 列出当前平台进程实际加载的附加检查，不访问项目或设备。
     *
     * @return 按套件 ID 排序的验收绑定摘要
     */
    @GetMapping
    public Result<List<TrustedBindingVo>> list() {
        return ResultUtils.success(bindings.list().stream().map(TrustedBindingVo::from).toList());
    }

    /**
     * 查询单个模板。不会返回原始配置。
     *
     * @param packageId 套件标识
     * @param revision 要检查的修订，留空读取最新版
     * @return 完整历史及所选版本的允许字段
     */
    @GetMapping("/{packageId}")
    public Result<BindingDetailVo> read(@PathVariable String packageId,
        @RequestParam(required = false) Long revision) {
        return ResultUtils.success(BindingDetailVo.from(bindings.read(packageId, revision)));
    }

    /**
     * 保存参数差异为待审批版本。
     *
     * @param packageId 套件标识
     * @param request 根据字段定义填写的表单
     * @param principal 当前管理员
     * @return 新草稿
     */
    @PutMapping("/{packageId}")
    public Result<BindingDetailVo> save(@PathVariable String packageId,
        @Valid @RequestBody BindingDetailVo.Draft request,
        Principal principal) {
        return ResultUtils.success(BindingDetailVo.from(bindings.save(packageId,
                    request.revision(),
                    request.values(),
                    principal.getName())));
    }

    /**
     * 启用选定草稿，仅对后续任务生效。
     *
     * @param packageId 套件标识
     * @param revision 待审批版本
     * @param principal 当前管理员
     * @return 生效版本与历史
     */
    @PostMapping("/{packageId}/{revision}/approve")
    public Result<BindingDetailVo> approve(@PathVariable String packageId,
        @PathVariable long revision,
        Principal principal) {
        return ResultUtils.success(BindingDetailVo.from(bindings.approve(packageId, revision, principal.getName())));
    }

    /**
     * 从旧版创建待审批草稿。
     *
     * @param packageId 套件标识
     * @param revision 要恢复的版本
     * @param request 最新版本校验
     * @param principal 当前管理员
     * @return 新草稿
     */
    @PostMapping("/{packageId}/{revision}/restore")
    public Result<BindingDetailVo> restore(@PathVariable String packageId,
        @PathVariable long revision,
        @Valid @RequestBody BindingDetailVo.Restore request,
        Principal principal) {
        return ResultUtils.success(BindingDetailVo.from(bindings.restore(packageId,
                    revision,
                    request.revision(),
                    principal.getName())));
    }
}
