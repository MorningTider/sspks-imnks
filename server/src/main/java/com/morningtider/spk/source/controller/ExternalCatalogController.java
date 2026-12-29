package com.morningtider.spk.source.controller;

import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalImportService;
import com.morningtider.spk.source.vo.ExternalImportVo;
import com.morningtider.spk.source.vo.ExternalPackageVo;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理端第三方 DSM 目录导入和来源查询接口。
 */
@RestController
@RequestMapping("/api/admin/sources")
public class ExternalCatalogController {

    @Resource
    private ExternalCatalogService externalCatalogService;

    @Resource
    private ExternalImportService externalImportService;

    /**
     * 预览上传的 DSM 目录快照。
     *
     * @param catalog 套件源 JSON 响应
     * @return 目录中的套件条目
     * @throws IOException 无法打开上传内容时抛出
     */
    @PostMapping("/preview")
    public Result<List<ExternalPackageVo>> preview(@RequestParam MultipartFile catalog) throws IOException {
        try (InputStream input = catalog.getInputStream()) {
            return ResultUtils.success(externalCatalogService
                    .preview(input)
                    .stream()
                    .map(ExternalPackageVo::from)
                    .toList());
        }
    }

    /**
     * 获取指定机型和 DSM 版本的远程目录快照。
     *
     * @param url 已配置允许访问的 HTTPS 套件源地址
     * @param firmware DSM 版本和构建号
     * @return 经校验的目录快照，JSON 响应中以 Base64 表示
     */
    @PostMapping("/fetch")
    public Result<byte[]> fetch(@RequestParam String url,
        @RequestParam String firmware,
        @RequestParam(required = false) String model) {
        return ResultUtils.success(externalCatalogService.fetchSnapshot(url, firmware, null, model));
    }

    /**
     * 将上传的 SPK 与来源目录条目核对后导入。
     *
     * @param catalog DSM 目录文件
     * @param index 目录条目序号，从零开始
     * @param file 要导入的 SPK
     * @return 已校验的安装包记录
     * @throws Exception 校验或存储失败
     */
    // prettier-ignore
    @PostMapping("/import")
    public Result<SpkArtifactVo> importPackage(@RequestParam MultipartFile catalog
            , @RequestParam int index
            , @RequestParam MultipartFile file) throws Exception {
        try (InputStream catalogInput = catalog.getInputStream();
                InputStream packageInput = file.getInputStream()) {
            return ResultUtils.success(SpkArtifactVo.from(externalImportService.importPackage(catalogInput, index, packageInput)));
        }
    }

    /**
     * 下载并导入已获再分发授权的第三方套件。
     *
     * @param catalog DSM 目录文件
     * @param index 目录条目序号，从零开始
     * @param redistributionConfirmed 用户确认拥有再分发权限
     * @return 已校验的安装包记录
     * @throws Exception 下载、校验或存储失败时抛出
     */
    // prettier-ignore
    @PostMapping("/import-remote")
    public Result<SpkArtifactVo> importRemote(@RequestParam MultipartFile catalog
            , @RequestParam int index
            , @RequestParam(defaultValue = "false") boolean redistributionConfirmed) throws Exception {
        try (InputStream catalogInput = catalog.getInputStream()) {
            return ResultUtils.success(SpkArtifactVo.from(externalImportService.importRemote(catalogInput,
                index, redistributionConfirmed)));
        }
    }

    /**
     * 查询指定安装包的第三方来源及校验信息。
     *
     * @param artifactId 安装包标识
     * @return 最近的来源记录
     */
    @GetMapping("/artifacts/{artifactId}")
    public Result<List<ExternalImportVo>> sources(@PathVariable String artifactId) {
        return ResultUtils.success(externalImportService
                .listSources(artifactId)
                .stream()
                .map(source ->
                    new ExternalImportVo(source.sourceUrl(),
                        source.md5(),
                        source.sha256(),
                        source.importedAt()))
                .toList());
    }
}
