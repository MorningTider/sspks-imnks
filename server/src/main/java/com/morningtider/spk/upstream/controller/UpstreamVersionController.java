package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.vo.UpstreamCandidateVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员手动预览仓库版本候选的接口。
 */
@RestController
@RequestMapping("/api/admin/upstream")
public class UpstreamVersionController {

    @Resource
    private UpstreamProjectService projects;

    /**
     * 获取 Release、指定 Tag 或指定分支对应的提交。
     *
     * @param repository HTTPS Git 仓库地址
     * @param source 版本来源，默认为 RELEASE。DEFAULT_BRANCH 预览会返回远端默认分支的实际名称和提交
     * @param ref 指定 Tag 或分支名
     * @param fallbackBranch 顺序回退最后尝试的分支
     * @param credentialId 源码拉取凭证
     * @param githubCredentialId GitHub API 凭证，留空继承平台设置
     * @param includePrereleases 是否包含原生发行协议标记的预发布
     * @param releaseTagPrefix 可选的 Release Tag 前缀
     * @param releaseAssetSuffix 可选的 SPK 文件名后缀
     * @return 上游版本候选
     */
    // prettier-ignore
    @GetMapping("/preview")
    public Result<UpstreamCandidateVo> preview(@RequestParam String repository
            , @RequestParam(defaultValue = "RELEASE") String source
            , @RequestParam(defaultValue = "") String ref
            , @RequestParam(defaultValue = "") String fallbackBranch
            , @RequestParam(required = false) String credentialId
            , @RequestParam(required = false) String githubCredentialId
            , @RequestParam(defaultValue = "false") boolean includePrereleases
            , @RequestParam(defaultValue = "") String releaseTagPrefix
            , @RequestParam(defaultValue = "") String releaseAssetSuffix) {
        return ResultUtils.success(UpstreamCandidateVo.from(projects.preview(new UpstreamProjectDto(null, null, repository, source, ref, fallbackBranch, credentialId, null, includePrereleases, releaseTagPrefix, releaseAssetSuffix, null, null, null, githubCredentialId))));
    }
}
