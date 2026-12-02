package com.morningtider.spk.repository.controller;

import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * DS920+ 套件中心及网页兼容目录查询入口。
 */
@RestController
public class DsmRepositoryController {

    @Resource
    private DsmRepositoryService repositoryService;

    @Value("${platform.repository-base-url}")
    private String baseUrl;

    /**
     * 返回配置了公开地址时可供 DS920+ 查询的套件目录。
     *
     * @param unique DSM 机型标识
     * @param arch DSM 架构
     * @param major 主版本
     * @param minor 次版本
     * @param build 构建号
     * @param channel 套件更新渠道
     * @param language DSM 三字母界面语言
     * @return DSM 原生套件列表
     */
    // prettier-ignore
    @GetMapping("/repository")
    public DsmRepositoryVo catalog(@RequestParam(defaultValue = "") String unique
            , @RequestParam(defaultValue = "") String arch
            , @RequestParam(defaultValue = "") String major
            , @RequestParam(defaultValue = "") String minor
            , @RequestParam(defaultValue = "") String build
            , @RequestParam(name = "package_update_channel", defaultValue = "stable") String channel
            , @RequestParam(defaultValue = "") String language) {
        String model = unique.replace(' ', '+');
        if (!List.of("stable", "beta").contains(channel) || baseUrl.isBlank() || !"synology_geminilake_920+".equalsIgnoreCase(model)
                || !"geminilake".equalsIgnoreCase(arch)
                || !"7".equals(major) || !minor.matches("[0-9]{1,3}")
                || !build.matches("[0-9]{1,10}")) {
            return new DsmRepositoryVo(List.of());
        }
        return repositoryService.catalog(major + "." + minor + "-" + build, baseUrl, language);
    }

    /**
     * 查询网页目录中符合 DS920+ 兼容声明的已发布套件。
     *
     * @param firmware 可选的 DSM 7 版本，格式为主版本.次版本-构建号
     * @return 符合条件的已发布套件版本
     */
    @GetMapping("/api/public/packages/ds920-plus")
    public Result<List<SpkArtifactVo>> compatiblePackages(@RequestParam(defaultValue = "") @Pattern(regexp = "(?:7[.][0-9]{1,3}-[0-9]{1,10})?") String firmware) {
        return ResultUtils.success(repositoryService
                .listCompatible(firmware)
                .stream()
                .map(SpkArtifactVo::from)
                .toList());
    }
}
