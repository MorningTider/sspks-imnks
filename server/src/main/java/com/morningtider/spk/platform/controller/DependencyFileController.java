package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.DependencyFileVerifier;
import com.morningtider.spk.platform.component.DependencyVerifications;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.vo.DependencySourcesVo;
import com.morningtider.spk.platform.vo.DependencyTimeoutVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员只可指定当前清单中的来源标识和代理，验证文件由服务端选定。
 */
@RestController
@RequestMapping("/api/admin/platform/settings/dependency-sources")
public class DependencyFileController {

    @Resource
    private DependencySourcesService sources;

    @Resource
    private DependencyVerifications checks;

    /**
     * 读取当前生态的手动检测时间设置。
     *
     * @param ecosystem 生态标识
     * @return 修订与生效秒数
     */
    @GetMapping("/timeouts/{ecosystem}")
    public Result<DependencyTimeoutVo> timeout(@PathVariable String ecosystem) {
        return ResultUtils.success(DependencyTimeoutVo.from(sources.timeout(ecosystem)));
    }

    /**
     * 单独保存生态检测时限，下载路由不随之改变。
     *
     * @param ecosystem 生态标识
     * @param request 原修订与检测时间
     * @param principal 当前管理员
     * @return 生效的检测预算和新修订
     */
    @PutMapping("/timeouts/{ecosystem}")
    public Result<DependencyTimeoutVo> saveTimeout(@PathVariable String ecosystem,
        @Valid @RequestBody DependencyTimeoutVo request,
        Principal principal) {
        return ResultUtils.success(DependencyTimeoutVo.from(sources.saveTimeout(ecosystem,
                    request.request(),
                    principal.getName())));
    }

    /**
     * 在平台端下载并验证指定来源的代表文件。
     *
     * @param probe 已保存的目录摘要、来源及代理
     * @return 本次核验结论
     */
    @PostMapping("/verify")
    public Result<DependencyFileVerifier.Report> verify(@RequestBody DependencySourcesVo.Probe probe) {
        return ResultUtils.success(checks
                .verify(probe.catalog(),
                    probe.ecosystem(),
                    new Route(probe.source(), probe.proxy()))
                .join());
    }

    /**
     * 开始后台样本验证。
     *
     * @param probe 已保存的目录摘要、来源及代理
     * @param principal 当前管理员
     * @return 任务标识及可用结果
     */
    @PostMapping("/verifications")
    public Result<DependencyVerifications.Status> start(@RequestBody DependencySourcesVo.Probe probe,
        Principal principal) {
        return ResultUtils.success(checks.start(principal.getName(),
                probe.catalog(),
                probe.ecosystem(),
                new Route(probe.source(), probe.proxy())));
    }

    /**
     * 读取当前管理员提交的验证结果。
     *
     * @param id 本次任务的标识
     * @param principal 当前管理员
     * @return 任务标识及可用结果
     */
    @GetMapping("/verifications/{id}")
    public Result<DependencyVerifications.Status> poll(@PathVariable String id,
        Principal principal) {
        return ResultUtils.success(checks.poll(principal.getName(), id));
    }
}
