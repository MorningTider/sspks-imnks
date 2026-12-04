package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.component.SpkDownloadStatisticsFilter;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.component.FileDownloadResponse;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开套件目录与安装包下载接口。
 */
@RestController
public class SpkArtifactPublicController {

    @Resource
    private PackageStore packages;

    @Resource
    private FileDownloadResponse fileDownloadResponse;

    /**
     * 查询已发布的安装包。
     *
     * @return 已发布的安装包列表
     */
    @GetMapping("/api/public/packages")
    public Result<List<SpkArtifactVo>> catalog() {
        List<SpkArtifactVo> artifacts = packages
            .list(true)
            .stream()
            .map(SpkArtifactVo::from)
            .toList();
        return ResultUtils.success(artifacts);
    }

    /**
     * 下载已发布的安装包。
     *
     * @param id 已发布安装包的记录标识
     * @param request 当前下载请求
     * @return 带下载文件名和 ETag 的 SPK 文件响应
     */
    // prettier-ignore
    @GetMapping("/downloads/{id}.spk")
    public ResponseEntity<FileSystemResource> download(@PathVariable String id, HttpServletRequest request) {
        SpkArtifactDto item = packages.find(id, true);
        String filename =
            item.getPackageId() + "_" + item.getVersion() + ".spk";
        ResponseEntity<FileSystemResource> response = fileDownloadResponse.create(packages.file(id),
            filename,
            item.getSha256());
        request.setAttribute(SpkDownloadStatisticsFilter.ARTIFACT_ID_ATTRIBUTE, id);
        return response;
    }

    /**
     * 读取已发布 SPK 的包内图标。
     *
     * @param id 安装包记录标识
     * @return PNG 图像，无图标时返回 404
     * @throws IOException 安装包读取失败时抛出
     */
    @GetMapping("/downloads/{id}/icon.png")
    public ResponseEntity<byte[]> icon(@PathVariable String id) throws IOException {
        byte[] icon = SpkInspector.readIcon(packages.file(id));
        if (icon == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noCache())
            .contentType(MediaType.IMAGE_PNG)
            .body(icon);
    }
}
