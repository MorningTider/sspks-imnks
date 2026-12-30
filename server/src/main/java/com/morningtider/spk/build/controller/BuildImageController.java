package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.component.BuildImageArchiveStore;
import com.morningtider.spk.build.component.ImageMirrorRoutes;
import com.morningtider.spk.build.service.BuildImageLifecycleService;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo;
import com.morningtider.spk.build.vo.BuildImageVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员查看及提交构建镜像缓存。
 */
@RestController
@RequestMapping("/api/admin/build-images")
public class BuildImageController {

    @Resource
    private BuildImageService images;

    @Resource
    private BuildImageArchiveStore archives;

    @Resource
    private ImageMirrorRoutes routes;

    @Resource
    private BuildImageLifecycleService lifecycle;

    /** 只读汇总当前、历史与运行中的镜像引用及各主机最新采样。 */
    @GetMapping("/lifecycle")
    public Result<BuildImageLifecycleVo> lifecycle() {
        return ResultUtils.success(lifecycle.overview());
    }

    /** 确认回收单个过期且无引用的受管试构建镜像。 */
    @PostMapping("/lifecycle/reclaim")
    public Result<BuildImageLifecycleVo.Reply> reclaim(@RequestBody BuildImageLifecycleVo.Request request,
        Principal principal) {
        return ResultUtils.success(lifecycle.reclaim(request, principal.getName()));
    }

    /**
     * 读取允许使用的仓库及最近的缓存任务。
     *
     * @return 构建镜像管理页面的数据
     */
    @GetMapping
    public Result<BuildImageVo.Settings> list() {
        return ResultUtils.success(new BuildImageVo.Settings(images.registries(),
                images.recent().stream().map(BuildImageVo::from).toList(),
                archives.enabled(),
                archives.maxBytes(),
                routes.configured()));
    }

    /**
     * 将镜像缓存请求加入构建节点队列。
     *
     * @param request 包含镜像名称及版本标签、固定摘要或离线镜像 ID 的请求
     * @return 保存的任务及当前状态
     */
    @PostMapping
    public Result<BuildImageVo> enqueue(@RequestBody BuildImageVo.Request request) {
        return ResultUtils.success(BuildImageVo.from(images.enqueue(request.image(), request.targetPlatform())));
    }

    /**
     * 上传本地导出的未压缩 Docker 归档。
     *
     * @param request 原始归档内容
     * @param image 预期完整镜像 ID
     * @return 已创建或复用的准备任务
     * @throws IOException 无法读取上传流
     */
    @PostMapping(path = "/offline", consumes = "application/x-tar")
    public Result<BuildImageVo> importArchive(HttpServletRequest request,
        @RequestHeader("X-Build-Image-Id") String image,
        @RequestHeader(value = "X-Build-Platform",
            required = false) String targetPlatform) throws IOException {
        try (InputStream stream = request.getInputStream()) {
            return ResultUtils.success(BuildImageVo.from(images.importArchive(stream,
                        request.getContentLengthLong(),
                        image,
                        targetPlatform)));
        }
    }
}
