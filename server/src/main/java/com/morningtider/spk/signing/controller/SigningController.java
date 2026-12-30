package com.morningtider.spk.signing.controller;

import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.signing.dto.SigningDto.Artifact;
import com.morningtider.spk.signing.dto.SigningDto.CertificateFile;
import com.morningtider.spk.signing.dto.SigningDto.Detached;
import com.morningtider.spk.signing.dto.SigningDto.Overview;
import com.morningtider.spk.signing.dto.SigningDto.PackageSummary;
import com.morningtider.spk.signing.dto.SigningDto.Page;
import com.morningtider.spk.signing.service.SpkSigningService;
import com.morningtider.spk.signing.vo.SigningVo.Change;
import com.morningtider.spk.signing.vo.SigningVo.Generate;
import com.morningtider.spk.signing.vo.SigningVo.Initialize;
import com.morningtider.spk.signing.vo.SigningVo.Issue;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员签发与验签入口。先从制品库核对实际文件，私钥与签名原文均不接受外部输入。
 */
@RestController
@RequestMapping("/api/admin/signing")
public class SigningController {

    @Resource
    private SpkSigningService signatures;

    @Resource
    private PackageStore packages;

    /**
     * 读取签发策略和证书历史。
     *
     * @return 签名策略和计数
     */
    @GetMapping
    public Result<Overview> overview() {
        return ResultUtils.success(signatures.overview());
    }

    /**
     * 仅在服务端首次生成持久密钥，不启用强制签名。
     *
     * @param actor 操作管理员
     * @param request 生成确认
     * @return 签发状态和历史包影响
     */
    @PostMapping("/master-key")
    public Result<Overview> generate(Principal actor,
        @RequestBody Generate request) {
        return ResultUtils.success(signatures.generateMasterKey(actor.getName(), request.confirmed()));
    }

    /**
     * 开启强制签名。
     *
     * @param actor 操作管理员
     * @param request 本次操作的确认信息
     * @return 首次启用后的证书和计数
     */
    @PostMapping("/initialize")
    public Result<Overview> initialize(Principal actor,
        @RequestBody Initialize request) {
        return ResultUtils.success(signatures.initialize(actor.getName(),
                request.confirmed(),
                request.backupConfirmed(),
                request.reviewId()));
    }

    /**
     * 退役当前私钥并生成新证书。
     *
     * @param actor 操作管理员
     * @param request 本次操作的确认信息
     * @return 轮换后的证书和计数
     */
    @PostMapping("/rotate")
    public Result<Overview> rotate(Principal actor,
        @RequestBody Change request) {
        return ResultUtils.success(signatures.rotate(actor.getName(),
                request.certificateId(),
                request.confirmed()));
    }

    /**
     * 撤销已退役证书，阻断其仍在使用的签名。
     *
     * @param actor 操作管理员
     * @param request 本次操作的确认信息
     * @return 撤销后的证书和计数
     */
    @PostMapping("/revoke")
    public Result<Overview> revoke(Principal actor,
        @RequestBody Change request) {
        return ResultUtils.success(signatures.revoke(actor.getName(),
                request.certificateId(),
                request.reason(),
                request.confirmed()));
    }

    /**
     * 导出证书和公钥。
     *
     * @param id 制品或证书标识
     * @return 公开证书与指纹
     */
    @GetMapping("/certificates/{id}")
    public Result<CertificateFile> certificate(@PathVariable String id) {
        return ResultUtils.success(signatures.certificate(id));
    }

    /**
     * 按签名状态筛选，再按套件标识分组分页。
     *
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页套件数
     * @return 最近入库优先的套件签名摘要
     */
    @GetMapping("/packages")
    public Result<ListPage<PackageSummary>> packages(@RequestParam(defaultValue = "ALL") String status,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size) {
        return ResultUtils.success(signatures.packages(status, page, size));
    }

    /**
     * 读取单个套件各版本及架构的签名记录，不读取 SPK 文件。
     *
     * @param packageId 完整套件标识
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页制品数
     * @return 按版本从新到旧排列的制品签名记录
     */
    @GetMapping("/packages/versions")
    public Result<ListPage<Artifact>> versions(@RequestParam String packageId,
        @RequestParam(defaultValue = "ALL") String status,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size) {
        return ResultUtils.success(signatures.versions(packageId, status, page, size));
    }

    /**
     * 按状态读取可管理制品的签名摘要。
     *
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页条数
     * @return 制品签名分页
     */
    @GetMapping("/artifacts")
    public Result<Page> artifacts(@RequestParam(defaultValue = "ALL") String status,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int size) {
        return ResultUtils.success(signatures.artifacts(status, page, size));
    }

    /**
     * 查看制品签名信息，不重新读取整个 SPK。
     *
     * @param id 制品或证书标识
     * @return 当前制品的签名状态
     */
    @GetMapping("/artifacts/{id}")
    public Result<Artifact> inspect(@PathVariable String id) {
        return ResultUtils.success(signatures.inspect(id));
    }

    /**
     * 对经人工核实摘要的历史制品补签或换签。
     *
     * @param actor 操作管理员
     * @param id 制品或证书标识
     * @param request 本次操作的确认信息
     * @return 签发后的核验结果
     */
    @PostMapping("/artifacts/{id}/sign")
    public Result<Artifact> sign(Principal actor,
        @PathVariable String id,
        @RequestBody Issue request) {
        return ResultUtils.success(signatures.sign(packages.verifyUnsignedFile(id),
                actor.getName(),
                request.certificateId(),
                request.sha256(),
                request.confirmed()));
    }

    /**
     * 独立校验实际安装包和清单签名。
     *
     * @param id 制品或证书标识
     * @return 文件与签名的核验结果
     */
    @PostMapping("/artifacts/{id}/verify")
    public Result<Artifact> verify(@PathVariable String id) {
        try {
            return ResultUtils.success(signatures.verify(packages.verifyUnsignedFile(id)));
        } catch (ArtifactException failure) {
            if (!ArtifactErrorCode.SPK_REVIEW_FILE_INVALID.getCode().equals(failure.getErrorCode())) throw failure;
            return ResultUtils.success(signatures.mismatch(id));
        }
    }

    /**
     * 文件和签名均有效时可导出分离式清单。
     *
     * @param id 制品或证书标识
     * @return 独立签名证明
     */
    @GetMapping("/artifacts/{id}/manifest")
    public Result<Detached> manifest(@PathVariable String id) {
        return ResultUtils.success(signatures.manifest(packages.verifyUnsignedFile(id)));
    }
}
