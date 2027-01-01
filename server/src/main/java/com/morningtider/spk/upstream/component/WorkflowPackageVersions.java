package com.morningtider.spk.upstream.component;

import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在任务入队时冻结分支或标签构建版本，失败补试仍然复用同一版本。 */
@Component
public class WorkflowPackageVersions {

    private static final Pattern TAG_BASE = Pattern.compile("[0-9]+(?:\\.[0-9]+){1,5}");
    private static final Pattern VERSION = Pattern.compile("([0-9]+(?:\\.[0-9]+){1,5})-([0-9]{1,9})");

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private BuildPipelineMapper recipes;

    /** 保存分支流水线前验证配方中的基础版本和最低修订号。 */
    public void validate(String info) {
        version(BuildPackageInfo.inspect(info));
    }

    /**
     * 取得同一提交和流水线修订使用的 SPK 版本，只有成功入队才保留预约。
     *
     * @param run 当前运行
     * @param commit 本次 Git 提交
     * @param recipe 已审批的组包修订
     * @return 含数字修订号的完整 SPK 版本
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String reserve(UpstreamWorkflowRunDo run,
        String commit,
        String recipe) {
        Map<String, String> info = approvedInfo(run, recipe);
        Matcher parsed = version(info);
        return reserveNumber(run,
            commit,
            info.get("package"),
            parsed.group(1),
            0,
            null,
            Long.parseLong(parsed.group(2)));
    }

    /** 使用本次取源解析出的版本为基础，避免同一标签重打包时覆盖历史 SPK。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public String reserveTag(UpstreamWorkflowRunDo run,
        String commit,
        String recipe,
        String tagVersion) {
        return resolveTag(run, commit, recipe, tagVersion, true);
    }

    /**
     * 普通标签按流程设置保留原版本或自动递增。已确认的重发总是独立预约，
     * 以便同一提交的附件更新、移回旧提交和重试能区分不同发布批次。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String resolveTag(UpstreamWorkflowRunDo run,
        String commit,
        String recipe,
        String tagVersion,
        boolean increment) {
        if (tagVersion == null) throw invalid();
        String reissueRoot = runs.reissueRoot(run.getId(), run.getProjectId());
        if (!increment && reissueRoot == null) return tagVersion;
        Matcher parsed = VERSION.matcher(tagVersion);
        boolean hasRevision = parsed.matches();
        String base = hasRevision ? parsed.group(1) : tagVersion;
        long floor = hasRevision ? Long.parseLong(parsed.group(2)) : 1;
        if (floor < 1 || base.length() > 54 || !TAG_BASE.matcher(base).matches()) throw invalid();
        return reserveNumber(run,
            commit,
            approvedInfo(run, recipe).get("package"),
            base,
            hasRevision ? floor : 0,
            reissueRoot,
            floor);
    }

    private Map<String, String> approvedInfo(UpstreamWorkflowRunDo run,
        String recipe) {
        BuildPipelineDo row = recipes.findRevision(run.getProjectId(), recipe);
        if (row == null || row.approvedBy() == null) throw invalid();
        return BuildPackageInfo.inspect(row.packageInfo());
    }

    // prettier-ignore
    private String reserveNumber(UpstreamWorkflowRunDo run
            , String commit
            , String packageId
            , String base
            , long tagRevision
            , String reissueRoot
            , long floor) {
        // 同一提交可打多个 -r 标签。分支和不带修订号的标签继续使用原来的预约范围。
        runs.reserveRevision(run, commit, packageId, base, tagRevision, reissueRoot, floor);
        Long revision = runs.reservedRevision(run, commit, packageId, base, tagRevision, reissueRoot);
        if (revision == null || revision > 999999999L) throw invalid();
        return base + "-" + revision;
    }

    private Matcher version(Map<String, String> info) {
        Matcher parsed = VERSION.matcher(info.get("version"));
        if (!parsed.matches() ||
            parsed.group(1).length() > 54 ||
            Long.parseLong(parsed.group(2)) < 1) throw invalid();
        return parsed;
    }

    private UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_REVISION_INVALID);
    }
}
