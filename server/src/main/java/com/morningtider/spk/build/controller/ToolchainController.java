package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.ProjectEnvironmentService;
import com.morningtider.spk.build.toolchain.LanguageRules;
import com.morningtider.spk.build.toolchain.ToolchainCacheSync;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.vo.ProjectEnvironmentVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理员构建环境与工具版本匹配。 */
@RestController
@RequestMapping("/api/admin/toolchains")
public class ToolchainController {

    @Resource
    private ToolchainCatalog catalog;

    @Resource
    private LanguageRules languages;

    /** 查看内置工具链和当前识别规则。 */
    @GetMapping("/languages")
    public Result<LanguageRules.View> languages() {
        return ResultUtils.success(languages.view());
    }

    /**
     * 保存语言识别和环境匹配规则。
     *
     * @param change 期望修订与新规则
     * @param principal 当前管理员
     * @return 生效策略
     */
    @PutMapping("/languages")
    public Result<LanguageRules.View> saveLanguages(@RequestBody LanguageRules.Change change,
        Principal principal) {
        return ResultUtils.success(languages.save(change, principal.getName()));
    }

    @Resource
    private ToolchainCacheSync cache;

    @Resource
    private ProjectEnvironmentService environments;

    /**
     * 对照任务的项目要求、保存的步骤和 Worker 上报记录。
     *
     * @param taskId 需要查看的构建任务
     * @return 只包含版本、镜像及对应来源的环境信息
     */
    @GetMapping("/tasks/{taskId}")
    public Result<ProjectEnvironmentVo> taskEnvironment(@PathVariable String taskId) {
        return ResultUtils.success(ProjectEnvironmentVo.from(environments.read(taskId)));
    }

    /**
     * 查询当前出口匹配的工具链目录缓存。
     *
     * @return 缓存统计和同步状态
     */
    @GetMapping("/cache")
    public Result<ToolchainCacheSync.Status> cacheStatus() {
        return ResultUtils.success(cache.status());
    }

    /**
     * 请求后台更新缓存，不启动构建。
     *
     * @return 缓存统计和同步状态
     */
    @PostMapping("/cache/sync")
    public Result<ToolchainCacheSync.Status> synchronize() {
        return ResultUtils.success(cache.sync());
    }

    /**
     * 核对已启用的工具链和固定版本记录。
     * @return 近期修订的锁定记录
     */
    @GetMapping
    public Result<ToolchainCatalog.Overview> list() {
        return ResultUtils.success(catalog.overview());
    }

    /**
     * 检查匹配条件对应的本地选项与已授权查询出口。
     * @param query 工具约束和目标平台
     * @return 预设名称、缓存时效与查询路径
     */
    @PostMapping("/options")
    public Result<ToolchainCatalog.Options> options(@RequestBody ToolchainCatalog.Query query) {
        return ResultUtils.success(catalog.options(query));
    }

    /**
     * 解析工作目录的工具版本，不执行源码或写入修订。
     * @param query 工具约束和目标平台
     * @param refresh 是否重新联网核验
     * @return 匹配的镜像摘要和工具版本
     */
    @PostMapping("/resolve")
    public Result<ToolchainCatalog.Resolution> resolve(@RequestBody ToolchainCatalog.Query query,
        @RequestParam(defaultValue = "false") boolean refresh) {
        return ResultUtils.success(refresh ? catalog.resolve(query, true) : catalog.resolve(query));
    }
}
