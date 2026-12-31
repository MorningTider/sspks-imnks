package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.DependencyFileVerifier;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.vo.DependencySourcesVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员只可指定当前清单中的来源标识和代理，验证文件由服务端选定。
 */
@RestController
public class DependencyFileController {

    @Resource
    private DependencySourcesService sources;

    @Resource
    private DependencyFileVerifier verifier;

    /**
     * 在平台端下载并验证指定来源的代表文件。
     *
     * @param probe 已保存的目录摘要、来源及代理
     * @return 本次核验结论
     */
    @PostMapping("/api/admin/platform/settings/dependency-sources/verify")
    public Result<DependencyFileVerifier.Report> verify(@RequestBody DependencySourcesVo.Probe probe) {
        Repository repository = sources.verificationSource(probe.catalog(),
            probe.ecosystem(),
            new Route(probe.source(), probe.proxy()));
        return ResultUtils.success(verifier.verify(repository, probe.proxy()));
    }
}
