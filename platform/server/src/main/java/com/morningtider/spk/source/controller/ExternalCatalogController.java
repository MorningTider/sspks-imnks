package com.morningtider.spk.source.controller;

import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalImportService;
import com.morningtider.spk.source.vo.ExternalPackageVo;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理端第三方 DSM 目录预览接口。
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
}
