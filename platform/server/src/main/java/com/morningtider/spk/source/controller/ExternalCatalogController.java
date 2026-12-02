package com.morningtider.spk.source.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.source.service.ExternalCatalogService;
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

    /**
     * 预览上传的 DSM 目录快照。
     *
     * @param catalog 套件源 JSON 响应
     * @return 目录中的套件条目
     * @throws IOException 无法打开上传内容时抛出
     */
    @PostMapping("/preview")
    public Result<List<ExternalPackageVo>> preview(
        @RequestParam MultipartFile catalog
    ) throws IOException {
        try (InputStream input = catalog.getInputStream()) {
            return ResultUtils.success(
                externalCatalogService
                    .preview(input)
                    .stream()
                    .map(ExternalPackageVo::from)
                    .toList()
            );
        }
    }
}
