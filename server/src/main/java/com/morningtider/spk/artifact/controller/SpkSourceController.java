package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.component.SpkReleaseEvidence;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.vo.SpkOriginVo;
import com.morningtider.spk.artifact.vo.SpkSourcePolicyVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仅向管理工作台提供来源策略和制品审计记录。
 */
@RestController
@RequestMapping("/api/admin/packages")
public class SpkSourceController {

    @Resource
    private SpkSourceService sources;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkReleaseEvidence releaseEvidence;

    /**
     * 查看当前来源策略。
     *
     * @return 策略和版本
     */
    @GetMapping("/source-policy")
    public Result<SpkSourcePolicyVo> current() {
        return ResultUtils.success(SpkSourcePolicyVo.from(sources.current()));
    }

    /**
     * 以当前版本更新来源策略。
     *
     * @param policy 编辑后的策略
     * @param actor 已认证管理员
     * @return 新策略
     */
    @PutMapping("/source-policy")
    public Result<SpkSourcePolicyVo> save(@RequestBody SpkSourcePolicyVo policy,
        Principal actor) {
        SpkSourcePolicy input = new SpkSourcePolicy(policy.version(),
            policy.allowManualUpload(),
            policy.requireWorkflowBuild(),
            policy.rules(),
            policy.allowManualDraftUpload(),
            policy.allowTrustedImports(),
            policy.releaseRules() == null
                ? sources.current().releaseRules()
                : policy.releaseRules());
        return ResultUtils.success(SpkSourcePolicyVo.from(sources.save(input, actor.getName())));
    }

    /**
     * 查看某个安装包首次和重复提交的来源证据。
     *
     * @param id 制品标识
     * @return 近期来源证据
     */
    @GetMapping("/{id}/origins")
    public Result<SpkOriginVo> history(@PathVariable String id) {
        SpkArtifactDto artifact = packages.adminArtifact(id);
        List<SpkOriginSnapshot> history = sources.history(id);
        boolean known = history.stream().anyMatch(SpkOriginSnapshot::initial);
        return ResultUtils.success(new SpkOriginVo(known,
                history,
                known ? null : artifact.getLegacyEvidence(),
                releaseEvidence.preview(artifact)));
    }
}
