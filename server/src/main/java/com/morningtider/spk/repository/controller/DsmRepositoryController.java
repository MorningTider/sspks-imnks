package com.morningtider.spk.repository.controller;

import com.morningtider.spk.artifact.component.SpkDownloadStatisticsFilter;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.component.DsmDownloadRouting;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.Download;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.RequestTarget;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmAcceptanceSourceVo;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * DSM 套件中心及网页兼容目录查询入口。
 */
@RestController
public class DsmRepositoryController {

    private static final String ACCEPTANCE = "/api/public/acceptance/{token}";
    private static final String ADMIN_ACCEPTANCE =
        "/api/admin/repository/ds920-plus/{packageId}/acceptance";

    @Resource
    private PlatformSettingsService targetPolicy;

    @Resource
    private DsmDownloadRouting routing;

    @Resource
    private DsmRepositoryService repositoryService;

    @Resource
    private DsmAcceptanceSourceService acceptanceSources;

    @Resource
    private FileDownloadResponse fileDownloadResponse;

    @Resource
    private PackageStore packages;

    @Value("${platform.repository-base-url}")
    private String baseUrl;

    /**
     * 按请求机型、芯片和固件返回可安装的公开套件。
     *
     * @param request 用于选择下载入口的连接信息
     * @param unique DSM 机型标识
     * @param arch DSM 架构
     * @param major 主版本
     * @param minor 次版本
     * @param build 构建号
     * @param channel 套件更新渠道
     * @param language DSM 三字母界面语言
     * @return DSM 原生套件列表
     */
    // prettier-ignore
    @RequestMapping(path = "/repository", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<DsmRepositoryVo> catalog(HttpServletRequest request
            , @RequestParam(defaultValue = "") String unique
            , @RequestParam(defaultValue = "") String arch
            , @RequestParam(defaultValue = "") String major
            , @RequestParam(defaultValue = "") String minor
            , @RequestParam(defaultValue = "") String build
            , @RequestParam(name = "package_update_channel", defaultValue = "stable") String channel
            , @RequestParam(defaultValue = "") String language) {
        String firmware = firmware(unique, arch, major, minor, build, channel);
        DsmRepositoryVo result = firmware == null || baseUrl.isBlank()
            ? new DsmRepositoryVo(List.of())
            : repositoryService.catalog(firmware, routing.baseFor(request), language, DsmTarget.device(unique, arch));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    /**
     * 读取限时验收源，沿用正式套件源的机型参数。
     */
    // prettier-ignore
    @RequestMapping(path = {ACCEPTANCE, ACCEPTANCE + "/"}, method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<DsmRepositoryVo> acceptanceCatalog(@PathVariable String token
            , @RequestParam(defaultValue = "") String unique
            , @RequestParam(defaultValue = "") String arch
            , @RequestParam(defaultValue = "") String major
            , @RequestParam(defaultValue = "") String minor
            , @RequestParam(defaultValue = "") String build
            , @RequestParam(name = "package_update_channel", defaultValue = "stable") String channel
            , @RequestParam(defaultValue = "") String language) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(acceptanceSources.catalog(token, firmware(unique, arch, major, minor, build, channel), language, DsmTarget.device(unique, arch)));
    }

    /**
     * 下载该验收地址当前提供的安装包，支持 DSM 续传。
     */
    @GetMapping(ACCEPTANCE + "/downloads/{id}.spk")
    public ResponseEntity<?> acceptanceDownload(@PathVariable String token,
        @PathVariable String id,
        HttpServletRequest request) throws IOException {
        Download download = acceptanceSources.download(token,
            id,
            downloadTarget(request));
        request.setAttribute(SpkDownloadStatisticsFilter.ARTIFACT_ID_ATTRIBUTE,
            id);
        String filename =
            download.artifact().getPackageId() +
            "_" +
            download.artifact().getVersion() +
            ".spk";
        return fileDownloadResponse.create(download.file(),
            filename,
            download.artifact().getSha256(),
            request);
    }

    /**
     * 读取该验收地址当前提供的套件图标。
     */
    @GetMapping(ACCEPTANCE + "/downloads/{id}/icon.png")
    public ResponseEntity<byte[]> acceptanceIcon(@PathVariable String token,
        @PathVariable String id,
        HttpServletRequest request) throws IOException {
        byte[] icon = SpkInspector.readIcon(acceptanceSources
                .download(token, id, downloadTarget(request))
                .file());
        if (icon == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.IMAGE_PNG)
            .body(icon);
    }

    /**
     * 读取验收版本及有效期。
     */
    @GetMapping(ADMIN_ACCEPTANCE)
    public Result<DsmAcceptanceSourceVo> acceptanceStatus(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        return ResultUtils.success(DsmAcceptanceSourceVo.from(acceptanceSources.status(packageId)));
    }

    /**
     * 选择指定版本，生成新地址或沿用当前仍有效的地址。
     */
    @PutMapping(ADMIN_ACCEPTANCE)
    public Result<DsmAcceptanceSourceVo> selectAcceptance(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId,
        @RequestParam String artifactId,
        @RequestParam(defaultValue = "false") boolean create) {
        return ResultUtils.success(DsmAcceptanceSourceVo.from(acceptanceSources.select(packageId, artifactId, create)));
    }

    /**
     * 撤销验收地址，结束目录与文件访问。
     */
    @DeleteMapping(ADMIN_ACCEPTANCE)
    public Result<Void> revokeAcceptance(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        acceptanceSources.revoke(packageId);
        return ResultUtils.success();
    }

    private RequestTarget downloadTarget(HttpServletRequest request) {
        return new RequestTarget(parameter(request, "unique"),
            parameter(request, "arch"),
            parameter(request, "major"),
            parameter(request, "minor"),
            parameter(request, "build"));
    }

    private String parameter(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values == null) return null;
        if (values.length != 1) throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        return values[0];
    }

    private String firmware(String unique,
        String arch,
        String major,
        String minor,
        String build,
        String channel) {
        if (!List.of("stable", "beta").contains(channel) ||
            DsmTarget.device(unique, arch) == null ||
            !major.matches("[7-9]|[1-9][0-9]{1,2}") ||
            !minor.matches("[0-9]{1,3}") ||
            !build.matches("[0-9]{1,10}")) {
            return null;
        }
        return major + "." + minor + "-" + build;
    }

    /**
     * 查询网页目录中符合 DS920+ 兼容声明的已发布套件。
     *
     * @param firmware 可选的 DSM 7 版本，格式为主版本.次版本-构建号
     * @return 符合条件的已发布套件版本
     */
    @GetMapping("/api/public/packages/ds920-plus")
    public Result<List<SpkArtifactVo>> compatiblePackages(@RequestParam(defaultValue = "") @Pattern(regexp = "(?:7[.][0-9]{1,3}-[0-9]{1,10})?") String firmware) {
        return ResultUtils.success(SpkArtifactVo.catalog(repositoryService.listCompatible(firmware)));
    }

    /**
     * 按公开访客输入的机型过滤目录。请求无权读取登记设备信息。
     *
     * @param unique DSM 机型标识
     * @param firmware 可选固件版本
     * @return 兼容的所有公开版本
     */
    @GetMapping("/api/public/packages/compatible")
    public Result<List<SpkArtifactVo>> byModel(@RequestParam String unique,
        @RequestParam(defaultValue = "") String firmware) {
        DsmTarget machine = DsmTarget.fromUnique(unique);
        if (machine == null ||
            (!firmware.isEmpty() &&
                !DsmCompatibility.supportedMinimum(firmware))) throw new ArtifactException(ArtifactErrorCode.SPK_CATALOG_MODEL);
        return ResultUtils.success(SpkArtifactVo.catalog(repositoryService.listCompatible(firmware, machine)));
    }

    @GetMapping("/api/admin/repository/ds920-plus/{packageId}/offered-version")
    public Result<OfferedVersion> offeredVersion(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        boolean configured = !baseUrl.isBlank();
        return ResultUtils.success(new OfferedVersion(configured,
                configured
                    ? repositoryService.offeredVersion(targetPolicy.acceptanceFirmware(),
                          packageId)
                    : null,
                packages.automaticPublicationPaused(packageId)));
    }

    /**
     * 将指定 DS920+ 套件切回经审核的历史版本。
     *
     * @param packageId 套件标识
     * @param artifactId 目标安装包记录
     * @param expectedVersion 管理员确认的当前供源版本
     * @param principal 已登录管理员
     * @return 切换后的供源版本
     */
    @PostMapping("/api/admin/repository/ds920-plus/{packageId}/rollback")
    public Result<OfferedVersion> rollback(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId,
        @RequestParam String artifactId,
        @RequestParam String expectedVersion,
        Principal principal) {
        if (baseUrl.isBlank()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        return ResultUtils.success(new OfferedVersion(true,
                repositoryService.rollback(targetPolicy.acceptanceFirmware(),
                    packageId,
                    artifactId,
                    expectedVersion,
                    principal.getName()),
                true));
    }

    /**
     * 解除供源回退产生的自动发布暂停。
     *
     * @param packageId 套件标识
     * @return 恢复后的当前供源信息
     */
    @PostMapping("/api/admin/repository/ds920-plus/{packageId}/resume-auto-publication")
    public Result<OfferedVersion> resumeAutomaticPublication(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        packages.resumeAutomaticPublication(packageId);
        return offeredVersion(packageId);
    }

    /** 读取套件级自动发布状态，可用于任意设备的供源回退。 */
    @GetMapping("/api/admin/repository/packages/{packageId}/automatic-publication")
    public Result<PublicationState> automaticPublication(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        return ResultUtils.success(new PublicationState(packages.automaticPublicationPaused(packageId)));
    }

    /** 恢复套件的自动发布，保留原有机器和审批条件。 */
    @PostMapping("/api/admin/repository/packages/{packageId}/resume-auto-publication")
    public Result<PublicationState> resumePublication(@PathVariable @Pattern(regexp = "[A-Za-z0-9_.-]{1,128}") String packageId) {
        packages.resumeAutomaticPublication(packageId);
        return automaticPublication(packageId);
    }

    /** 套件级回退暂停标记。 */
    public record PublicationState(boolean automaticPublicationPaused) {}

    public record OfferedVersion(boolean configured,
        String version,
        boolean automaticPublicationPaused) {}
}
