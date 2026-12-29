package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.dto.SpkUploadFailure;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkDownloadService;
import com.morningtider.spk.artifact.service.SpkUploadHistoryService;
import com.morningtider.spk.artifact.vo.PublicationTargetVo;
import com.morningtider.spk.artifact.vo.SpkArtifactPageVo;
import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.artifact.vo.SpkCompatibilityVo;
import com.morningtider.spk.artifact.vo.SpkDownloadStatisticsVo;
import com.morningtider.spk.artifact.vo.SpkDsmPresentationVo;
import com.morningtider.spk.artifact.vo.SpkPublicationEventVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.repository.dto.CatalogCreditDto;
import com.morningtider.spk.repository.dto.DsmCategoryDto;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.service.RepositoryRetentionService;
import com.morningtider.spk.repository.vo.CatalogCreditVo;
import com.morningtider.spk.repository.vo.DsmCategoryVo;
import jakarta.annotation.Resource;
import java.security.Principal;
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
import org.springframework.web.multipart.MultipartFile;

/**
 * 后台安装包管理接口。
 */
@RestController
@RequestMapping("/api/admin/packages")
public class SpkArtifactAdminController {

    @Resource
    private PackageStore packages;

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private RepositoryRetentionService retention;

    @Resource
    private SpkDownloadService spkDownloadService;

    @Resource
    private SpkUploadHistoryService uploadHistory;

    /** 查询单个版本的目录署名，空字段表示保留原始 INFO。 */
    @GetMapping("/{id}/catalog-credit")
    public Result<CatalogCreditVo> catalogCredit(@PathVariable String id) {
        CatalogCreditDto data = repository.credit(id);
        return ResultUtils.success(new CatalogCreditVo(data.developer(),
                data.developerUrl(),
                data.publisher()));
    }

    /** 保存管理员补充的目录署名，不修改安装包。 */
    @PutMapping("/{id}/catalog-credit")
    public Result<Void> saveCatalogCredit(@PathVariable String id,
        @RequestBody CatalogCreditVo credit) {
        repository.saveCredit(id,
            new CatalogCreditDto(credit.developer(),
                credit.developerUrl(),
                credit.publisher()));
        return ResultUtils.success();
    }

    /**
     * 预览超过指定保留期的未引用草稿。
     *
     * @param minimumAgeDays 草稿保留天数
     * @return 最多 100 条可复核的草稿
     */
    @GetMapping("/retention-candidates")
    public Result<List<SpkArtifactVo>> retentionCandidates(@RequestParam int minimumAgeDays) {
        return ResultUtils.success(packages
                .retentionCandidates(minimumAgeDays)
                .stream()
                .map(SpkArtifactVo::from)
                .toList());
    }

    /**
     * 归档仍符合保留条件的草稿。
     *
     * @param id 草稿标识
     * @param minimumAgeDays 预览使用的保留天数
     * @param principal 当前管理员
     * @return 归档结果
     */
    // prettier-ignore
    @PostMapping("/{id}/archive")
    public Result<Void> archive(@PathVariable String id
            , @RequestParam int minimumAgeDays
            , Principal principal) {
        packages.archiveCandidate(id, minimumAgeDays, principal.getName());
        return ResultUtils.success();
    }

    /**
     * 将归档的安装包恢复为草稿。
     *
     * @param id 安装包标识
     * @param principal 当前管理员
     * @return 恢复结果
     */
    // prettier-ignore
    @PostMapping("/{id}/restore")
    public Result<Void> restore(@PathVariable String id
            , Principal principal) {
        packages.state(id, "DRAFT", principal.getName());
        return ResultUtils.success();
    }

    /**
     * 清理已过恢复期的归档安装包文件，或重试未完成的清理。
     *
     * @param id 安装包标识
     * @param principal 当前管理员
     * @return 清理结果
     */
    // prettier-ignore
    @PostMapping("/{id}/purge")
    public Result<Void> purge(@PathVariable String id
            , Principal principal) {
        retention.purge(id, principal.getName());
        return ResultUtils.success();
    }

    /** 永久删除指定的未发布、已下架或已撤回版本及安装包文件。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        packages.deleteUnpublished(id);
        return ResultUtils.success();
    }

    /**
     * 查询指定安装包的下载统计。
     *
     * @param id 安装包标识
     * @return 累计下载请求数
     */
    @GetMapping("/{id}/download-statistics")
    public Result<SpkDownloadStatisticsVo> downloadStatistics(@PathVariable String id) {
        packages.find(id, false);
        return ResultUtils.success(new SpkDownloadStatisticsVo(spkDownloadService.countDownloads(id)));
    }

    /**
     * 查询安装包声明的兼容范围和说明。
     *
     * @param id 安装包标识
     * @return SPK 中声明的兼容信息
     */
    @GetMapping("/{id}/compatibility")
    public Result<SpkCompatibilityVo> compatibility(@PathVariable String id) {
        SpkCompatibilityDto info = packages.compatibility(id);
        return ResultUtils.success(new SpkCompatibilityVo(info.minimumDsm(),
                info.maximumDsm(),
                info.models(),
                info.excludedModels(),
                info.excludedArchitectures(),
                info.maintainer(),
                info.description()));
    }

    /**
     * 读取已入库并通过摘要校验的 SPK 套件中心声明。
     *
     * @param id 安装包标识
     * @return DSM 展示字段、打开入口和依赖声明
     */
    @GetMapping("/{id}/dsm-presentation")
    public Result<SpkDsmPresentationVo> dsmPresentation(@PathVariable String id) {
        return ResultUtils.success(SpkDsmPresentationVo.from(packages.dsmPresentation(id)));
    }

    /**
     * 查询后台安装包列表。
     *
     * @return 管理端可见的安装包列表
     */
    @GetMapping
    public Result<List<SpkArtifactVo>> list() {
        List<SpkArtifactVo> artifacts = packages
            .listForAdmin()
            .stream()
            .map(SpkArtifactVo::from)
            .toList();
        return ResultUtils.success(artifacts);
    }

    /**
     * 查询后台安装包或审批队列的一页。
     *
     * @param page 页码，从 1 开始
     * @param pageSize 每页数量
     * @param queue 审批队列筛选
     * @return 当前页及记录数
     */
    @GetMapping("/page")
    public Result<SpkArtifactPageVo> page(@RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "25") int pageSize,
        @RequestParam(defaultValue = "") String queue,
        @RequestParam(defaultValue = "false") boolean grouped,
        @RequestParam(required = false) String packageId,
        @RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String state,
        @RequestParam(defaultValue = "false") boolean manual) {
        return ResultUtils.success(SpkArtifactPageVo.from(packages.pageForAdmin(page,
                    pageSize,
                    queue,
                    grouped,
                    packageId,
                    keyword,
                    state,
                    manual)));
    }

    /**
     * 获取可用于从属套件输入的目录标识。
     *
     * @return 已入库的去重套件标识
     */
    @GetMapping("/package-ids")
    public Result<List<String>> packageIds() {
        return ResultUtils.success(packages.packageIds());
    }

    /** 读取指定套件的版本历史。 */
    @GetMapping("/versions")
    public Result<List<SpkArtifactVo>> versions(@RequestParam String packageId) {
        return ResultUtils.success(packages
                .versionsForAdmin(packageId)
                .stream()
                .map(SpkArtifactVo::from)
                .toList());
    }

    /** 读取单个安装包。 */
    @GetMapping("/{id}")
    public Result<SpkArtifactVo> artifact(@PathVariable String id) {
        return ResultUtils.success(SpkArtifactVo.from(packages.adminArtifact(id)));
    }

    /**
     * 查询 DSM 标准分类及当前套件的选择。
     *
     * @param id 安装包标识
     * @return 全部可选分类及其勾选状态
     */
    @GetMapping("/{id}/dsm-categories")
    public Result<List<DsmCategoryVo>> dsmCategories(@PathVariable String id) {
        List<String> selected = repository.dsmCategories(id);
        return ResultUtils.success(DsmCategoryDto.OPTIONS.stream()
                .map(option ->
                    new DsmCategoryVo(option.id(),
                        option.name(),
                        selected.contains(option.id())))
                .toList());
    }

    /**
     * 更新同一套件所有版本共用的 DSM 分类。
     *
     * @param id 安装包标识
     * @param categories 分类标识，空数组清除配置
     * @return 保存结果
     */
    // prettier-ignore
    @PutMapping("/{id}/dsm-categories")
    public Result<Void> saveDsmCategories(@PathVariable String id
            , @RequestBody List<String> categories) {
        repository.saveDsmCategories(id, categories);
        return ResultUtils.success();
    }

    /**
     * 修改安装包所属套件的分类。
     *
     * @param id 安装包标识
     * @param category 分类名称，空字符串清除分类
     * @return 保存结果
     */
    // prettier-ignore
    @PutMapping("/{id}/category")
    public Result<Void> categorize(@PathVariable String id
            , @RequestParam String category) {
        packages.categorize(id, category);
        return ResultUtils.success();
    }

    /**
     * 上传安装包并保存为草稿。
     *
     * @param file 上传的 SPK 文件
     * @return 校验并保存后的安装包信息
     * @throws Exception 无法保存安装包或计算摘要时抛出
     */
    // prettier-ignore
    @PostMapping
    public Result<SpkArtifactVo> upload(@RequestParam MultipartFile file, Principal principal) throws Exception {
        return ResultUtils.success(SpkArtifactVo.from(uploadHistory.upload(file, principal.getName())));
    }

    /** 按文件名、诊断、账号及错误码查询后台上传失败历史。 */
    @GetMapping("/upload-failures")
    public Result<ListPage<SpkUploadFailure>> uploadFailures(@RequestParam(defaultValue = "") String keyword,
        @RequestParam(defaultValue = "") String errorCode,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize) {
        return ResultUtils.success(uploadHistory.failures(keyword, errorCode, page, pageSize));
    }

    /**
     * 审核通过指定草稿或已撤回安装包。
     *
     * @param id 安装包记录标识
     * @param principal 当前登录管理员
     * @return 审核结果
     */
    @PostMapping("/{id}/approve")
    public Result<Void> approve(@PathVariable String id, Principal principal) {
        packages.state(id, "APPROVED", principal.getName());
        return ResultUtils.success();
    }

    /**
     * 暂时下架已发布的安装包，保留再次发布的资格。
     *
     * @param id 安装包记录标识
     * @param principal 当前登录管理员
     * @return 下架结果
     */
    @PostMapping("/{id}/unlist")
    public Result<Void> unlist(@PathVariable String id, Principal principal) {
        packages.state(id, "UNLISTED", principal.getName());
        return ResultUtils.success();
    }

    /**
     * 发布指定安装包。
     *
     * @param id 待发布的安装包记录标识
     * @param principal 当前登录管理员
     * @param target 手动发布 noarch 时选择的依赖检查设备
     * @return 发布成功的响应
     */
    @PostMapping("/{id}/publish")
    public Result<Void> publish(@PathVariable String id,
        @RequestBody(required = false) PublicationTargetVo target,
        Principal principal) {
        if (target == null) packages.state(id,
            "PUBLISHED",
            principal.getName());
        else packages.publishForTarget(id,
            PublicationTargetVo.toDto(target),
            principal.getName());
        return ResultUtils.success();
    }

    /**
     * 撤回指定安装包。
     *
     * @param id 待撤回的安装包记录标识
     * @param principal 当前登录管理员
     * @return 撤回成功的响应
     */
    @PostMapping("/{id}/withdraw")
    public Result<Void> withdraw(@PathVariable String id, Principal principal) {
        packages.state(id, "WITHDRAWN", principal.getName());
        return ResultUtils.success();
    }

    /**
     * 查看指定安装包的发布和撤回历史。
     *
     * @param id 安装包记录标识
     * @return 按时间从新到旧排列的审计记录
     */
    @GetMapping("/{id}/publication-history")
    public Result<List<SpkPublicationEventVo>> publicationHistory(@PathVariable String id) {
        List<SpkPublicationEventVo> events = packages
            .publicationHistory(id)
            .stream()
            .map(SpkPublicationEventVo::from)
            .toList();
        return ResultUtils.success(events);
    }
}
