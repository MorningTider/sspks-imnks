package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.build.vo.BuildDependencyArchiveVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员查询并导入离线构建依赖归档。
 */
@RestController
@RequestMapping("/api/admin/build-dependencies")
public class BuildDependencyArchiveController {

    @Resource
    private BuildDependencyArchiveService archives;

    /**
     * 读取归档导入限制和近期归档。
     *
     * @return 归档管理数据
     */
    @GetMapping
    public Result<BuildDependencyArchiveVo.Settings> list() {
        BuildDependencyArchiveDto.Settings current = archives.list();
        return ResultUtils.success(new BuildDependencyArchiveVo.Settings(current.enabled(),
                current.maxUploadBytes(),
                current
                    .archives()
                    .stream()
                    .map(BuildDependencyArchiveVo::from)
                    .toList(),
                current
                    .mirrors()
                    .stream()
                    .map(mirror ->
                        new BuildDependencyArchiveVo.Mirror(mirror.origin(),
                            mirror.authenticated()))
                    .toList(),
                current.proxyEnabled()));
    }

    /**
     * 校验并保存离线依赖归档。
     *
     * @param request 内容为压缩后 tar 归档的上传请求
     * @param sha256 预期摘要，可留空
     * @return 可在流水线引用的摘要及归档元数据
     * @throws IOException 读取上传数据失败
     */
    @PostMapping(consumes = "application/gzip")
    public Result<BuildDependencyArchiveVo> upload(HttpServletRequest request,
        @RequestHeader(name = "X-Dependency-SHA256",
            required = false) String sha256) throws IOException {
        try (InputStream content = request.getInputStream()) {
            return ResultUtils.success(BuildDependencyArchiveVo.from(archives.upload(content,
                        request.getContentLengthLong(),
                        sha256)));
        }
    }

    /**
     * 下载允许来源的依赖归档，并按预期摘要保存。
     *
     * @param request 镜像文件地址及预期 SHA-256
     * @return 已导入的归档
     */
    @PostMapping("/fetch")
    public Result<BuildDependencyArchiveVo> fetch(@RequestBody BuildDependencyArchiveVo.MirrorRequest request) {
        return ResultUtils.success(BuildDependencyArchiveVo.from(archives.fetch(request.url(), request.sha256())));
    }
}
