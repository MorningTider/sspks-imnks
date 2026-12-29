package com.morningtider.spk.source.controller;

import com.morningtider.spk.artifact.vo.PublicationTargetVo;
import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalDraftRuleDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageSelectionDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.dto.ExternalSourceSyncDto;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.SourceRow;
import com.morningtider.spk.source.service.ExternalDraftRuleService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.source.service.ExternalSourceSyncService;
import com.morningtider.spk.source.vo.ExternalCatalogMatrixVo;
import com.morningtider.spk.source.vo.ExternalDraftRuleRequest;
import com.morningtider.spk.source.vo.ExternalDraftRuleVo;
import com.morningtider.spk.source.vo.ExternalMatrixImportRequest;
import com.morningtider.spk.source.vo.ExternalPackageVo;
import com.morningtider.spk.source.vo.ExternalSourceConfigRequest;
import com.morningtider.spk.source.vo.ExternalSourceConfigVo;
import com.morningtider.spk.source.vo.ExternalSourceSyncRequest;
import com.morningtider.spk.source.vo.ExternalSourceSyncVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员查询和保存第三方套件源配置的接口。
 */
@RestController
@RequestMapping("/api/admin/sources/configurations")
public class ExternalSourceConfigController {

    @Resource
    private ExternalSourceConfigService configs;

    @Resource
    private ExternalSourceSyncService sync;

    @Resource
    private ExternalDraftRuleService drafts;

    /**
     * 查询已保存的套件源配置。
     *
     * @return 可选用的套件源
     */
    @GetMapping
    public Result<List<ExternalSourceConfigVo>> list() {
        return ResultUtils.success(configs.list().stream().map(this::toVo).toList());
    }

    /** 读取套件源及其调度状态的分页列表。 */
    @GetMapping("/page")
    public Result<ListPage<SourceRow>> page(@RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String status) {
        return ResultUtils.success(configs.page(page, pageSize, keyword, status));
    }

    /**
     * 新建套件源配置。
     *
     * @param request 套件源配置
     * @return 保存后的配置
     */
    @PostMapping
    public Result<ExternalSourceConfigVo> create(@RequestBody ExternalSourceConfigRequest request) {
        return save(null, request);
    }

    /**
     * 更新套件源配置。
     *
     * @param id 套件源标识
     * @param request 更新内容
     * @return 保存后的配置
     */
    @PutMapping("/{id}")
    public Result<ExternalSourceConfigVo> update(@PathVariable String id,
        @RequestBody ExternalSourceConfigRequest request) {
        return save(id, request);
    }

    /**
     * 使用已保存配置读取目录快照。
     *
     * @param id 套件源标识
     * @return 经校验的目录快照
     */
    @PostMapping("/{id}/fetch")
    public Result<byte[]> fetch(@PathVariable String id) {
        return ResultUtils.success(configs.fetchSnapshot(id));
    }

    /**
     * 下载同源私有 SPK，核对选中版本及校验值后导入草稿。
     *
     * @param id 已保存的套件源标识
     * @param selection 已预览的目录条目
     * @param redistributionConfirmed 是否确认再分发权限
     * @return 导入后的草稿
     * @throws Exception 下载或校验失败
     */
    @PostMapping("/{id}/import-authenticated")
    public Result<SpkArtifactVo> importAuthenticated(@PathVariable String id,
        @RequestBody ExternalPackageSelectionDto selection,
        @RequestParam(defaultValue = "false") boolean redistributionConfirmed) throws Exception {
        return ResultUtils.success(SpkArtifactVo.from(configs.importAuthenticated(id,
                    selection,
                    redistributionConfirmed)));
    }

    /**
     * 合并已保存套件源针对多个 DSM 目标返回的目录。
     *
     * @param id 已保存的套件源标识
     * @param targets 机型、架构和 DSM 构建号
     * @return 带匹配目标的套件变体
     */
    @PostMapping("/{id}/matrix")
    public Result<List<ExternalCatalogMatrixVo>> queryMatrix(@PathVariable String id,
        @RequestBody List<ExternalCatalogMatrixVo.Target> targets) {
        List<ExternalCatalogMatchDto> matches = configs.queryMatrix(id,
            toTargets(targets));
        return ResultUtils.success(matches
                .stream()
                .map(match ->
                    new ExternalCatalogMatrixVo(ExternalPackageVo.from(match.entry()),
                        match.arch(),
                        match
                            .targets()
                            .stream()
                            .map(target ->
                                new ExternalCatalogMatrixVo.Target(target.unique(),
                                    target.arch(),
                                    target.firmware()))
                            .toList()))
                .toList());
    }

    /**
     * 加载套件源保存的查询目标。
     *
     * @param id 套件源标识
     * @return 查询目标
     */
    @GetMapping("/{id}/matrix")
    public Result<List<ExternalCatalogMatrixVo.Target>> loadMatrix(@PathVariable String id) {
        return ResultUtils.success(configs.loadMatrix(id).stream().map(this::toTarget).toList());
    }

    /**
     * 保存套件源查询目标。
     *
     * @param id 套件源标识
     * @param targets DSM 查询目标
     * @return 保存后的目标
     */
    @PutMapping("/{id}/matrix")
    public Result<List<ExternalCatalogMatrixVo.Target>> saveMatrix(@PathVariable String id,
        @RequestBody List<ExternalCatalogMatrixVo.Target> targets) {
        return ResultUtils.success(configs
                .saveMatrix(id, toTargets(targets))
                .stream()
                .map(this::toTarget)
                .toList());
    }

    /**
     * 按目标重新读取目录并导入选中的安装包。
     *
     * @param id 套件源标识
     * @param request 目标、套件标识及再分发确认
     * @return 导入后的草稿
     * @throws Exception 下载或校验失败
     */
    @PostMapping("/{id}/matrix/import")
    public Result<SpkArtifactVo> importMatrix(@PathVariable String id,
        @RequestBody ExternalMatrixImportRequest request) throws Exception {
        ExternalCatalogMatrixVo.Target target = request.target();
        ExternalCatalogTargetDto selectedTarget =
            target == null
                ? null
                : new ExternalCatalogTargetDto(target.unique(),
                      target.arch(),
                      target.firmware());
        ExternalMatrixSelectionDto selection = new ExternalMatrixSelectionDto(selectedTarget,
            request.packageId(),
            request.version(),
            request.md5(),
            request.size(),
            request.useDownloadToken());
        return ResultUtils.success(SpkArtifactVo.from(configs.importMatrixSelection(id,
                    selection,
                    request.redistributionConfirmed())));
    }

    /**
     * 查看第三方源的定时发现计划和最近结果。
     *
     * @param id 套件源标识
     * @return 发现状态
     */
    @GetMapping("/{id}/sync")
    public Result<ExternalSourceSyncVo> syncState(@PathVariable String id) {
        return ResultUtils.success(toSyncVo(sync.state(id)));
    }

    /**
     * 保存第三方源的定时发现间隔。
     *
     * @param id 套件源标识
     * @param request 发现间隔配置
     * @return 更新后的状态
     */
    @PutMapping("/{id}/sync")
    public Result<ExternalSourceSyncVo> configureSync(@PathVariable String id,
        @RequestBody ExternalSourceSyncRequest request) {
        return ResultUtils.success(toSyncVo(sync.configure(id, request.intervalMinutes())));
    }

    /**
     * 列出第三方套件的自动草稿规则。
     *
     * @param id 套件源标识
     * @return 已保存的规则
     */
    @GetMapping("/{id}/draft-rules")
    public Result<List<ExternalDraftRuleVo>> draftRules(@PathVariable String id) {
        return ResultUtils.success(drafts.list(id).stream().map(this::toDraftRule).toList());
    }

    /**
     * 保存管理员确认的自动草稿规则。
     *
     * @param id 套件源标识
     * @param request 套件、架构及再分发确认
     * @return 已保存规则
     */
    @PostMapping("/{id}/draft-rules")
    public Result<ExternalDraftRuleVo> saveDraftRule(@PathVariable String id,
        @RequestBody ExternalDraftRuleRequest request) {
        ExternalDraftRuleDto draft = new ExternalDraftRuleDto(null,
            request.packageId(),
            request.arch(),
            request.useDownloadToken(),
            null,
            true,
            request.publishFirmware(),
            PublicationTargetVo.toDto(request.publishTarget()));
        return ResultUtils.success(toDraftRule(drafts.save(id, draft, request.redistributionConfirmed())));
    }

    /**
     * 停止此规则的后续自动下载。
     *
     * @param id 套件源标识
     * @param ruleId 规则标识
     * @return 操作结果
     */
    @DeleteMapping("/{id}/draft-rules/{ruleId}")
    public Result<Void> removeDraftRule(@PathVariable String id,
        @PathVariable String ruleId) {
        drafts.remove(id, ruleId);
        return ResultUtils.success(null);
    }

    private ExternalDraftRuleVo toDraftRule(ExternalDraftRuleDto rule) {
        return new ExternalDraftRuleVo(rule.id(),
            rule.packageId(),
            rule.arch(),
            rule.useDownloadToken(),
            rule.lastVersion(),
            rule.active(),
            rule.publishFirmware(),
            PublicationTargetVo.from(rule.publishTarget()));
    }

    private ExternalSourceSyncVo toSyncVo(ExternalSourceSyncDto dto) {
        return new ExternalSourceSyncVo(dto.intervalMinutes(),
            dto.nextCheck(),
            dto.checkedAt(),
            dto.outcome(),
            dto.errorCode(),
            dto.variantCount(),
            dto.removedCount());
    }

    private List<ExternalCatalogTargetDto> toTargets(List<ExternalCatalogMatrixVo.Target> targets) {
        return targets
            .stream()
            .map(target ->
                target == null
                    ? null
                    : new ExternalCatalogTargetDto(target.unique(),
                          target.arch(),
                          target.firmware()))
            .toList();
    }

    private ExternalCatalogMatrixVo.Target toTarget(ExternalCatalogTargetDto target) {
        return new ExternalCatalogMatrixVo.Target(target.unique(),
            target.arch(),
            target.firmware());
    }

    private Result<ExternalSourceConfigVo> save(String id,
        ExternalSourceConfigRequest request) {
        ExternalSourceConfigDto draft = new ExternalSourceConfigDto(id,
            request.getName(),
            request.getUrl(),
            request.getFirmware(),
            request.getModel());
        return ResultUtils.success(toVo(configs.save(id, draft, request.getToken())));
    }

    private ExternalSourceConfigVo toVo(ExternalSourceConfigDto dto) {
        return new ExternalSourceConfigVo(dto.id(),
            dto.name(),
            dto.url(),
            dto.firmware(),
            dto.model());
    }
}
