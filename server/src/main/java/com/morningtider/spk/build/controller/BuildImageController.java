package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.vo.BuildImageVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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

    /**
     * 读取允许使用的仓库及最近的缓存任务。
     *
     * @return 构建镜像管理页面的数据
     */
    @GetMapping
    public Result<BuildImageVo.Settings> list() {
        return ResultUtils.success(new BuildImageVo.Settings(images.registries(),
                images.recent().stream().map(BuildImageVo::from).toList()));
    }

    /**
     * 将镜像缓存请求加入构建节点队列。
     *
     * @param request 包含固定摘要的镜像引用
     * @return 保存的任务及当前状态
     */
    @PostMapping
    public Result<BuildImageVo> enqueue(@RequestBody BuildImageVo.Request request) {
        return ResultUtils.success(BuildImageVo.from(images.enqueue(request.image())));
    }
}
