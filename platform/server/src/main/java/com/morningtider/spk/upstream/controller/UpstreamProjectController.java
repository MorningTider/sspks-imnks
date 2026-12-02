package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.artifact.vo.SpkArtifactVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.vo.UpstreamAssetImportRequest;
import com.morningtider.spk.upstream.vo.UpstreamCandidateVo;
import com.morningtider.spk.upstream.vo.UpstreamFailureVo;
import com.morningtider.spk.upstream.vo.UpstreamProjectVo;
import com.morningtider.spk.upstream.vo.UpstreamScheduleVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端上游项目配置接口。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects")
public class UpstreamProjectController {

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private UpstreamScheduleService upstreamScheduleService;

    /**
     * 查询已保存的版本来源配置。
     *
     * @return 项目配置列表
     */
    @GetMapping
    public Result<List<UpstreamProjectVo>> list() {
        return ResultUtils.success(projects.list().stream().map(UpstreamProjectVo::from).toList());
    }

    /**
     * 保存新项目。
     *
     * @param draft 待保存配置
     * @return 新项目
     */
    @PostMapping
    public Result<UpstreamProjectVo> create(@RequestBody UpstreamProjectVo draft) {
        return ResultUtils.success(UpstreamProjectVo.from(projects.save(null, draft.toDraft())));
    }

    /**
     * 修改已有项目。
     *
     * @param id 项目标识
     * @param draft 新版本来源配置
     * @return 更新后的项目
     */
    // prettier-ignore
    @PutMapping("/{id}")
    public Result<UpstreamProjectVo> update(@PathVariable String id
            , @RequestBody UpstreamProjectVo draft) {
        return ResultUtils.success(UpstreamProjectVo.from(projects.save(id, draft.toDraft())));
    }

    /**
     * 读取项目定期检测间隔。
     *
     * @param id 项目标识
     * @return 项目检测周期
     */
    @GetMapping("/{id}/schedule")
    public Result<UpstreamScheduleVo> schedule(@PathVariable String id) {
        return ResultUtils.success(new UpstreamScheduleVo(upstreamScheduleService.interval(id)));
    }

    /**
     * 修改项目定期检测间隔。
     *
     * @param id 项目标识
     * @param intervalMinutes 分钟数，零表示跟随平台
     * @return 保存后的周期
     */
    // prettier-ignore
    @PutMapping("/{id}/schedule")
    public Result<UpstreamScheduleVo> updateSchedule(@PathVariable String id
            , @RequestParam int intervalMinutes) {
        return ResultUtils.success(new UpstreamScheduleVo(upstreamScheduleService.setInterval(id, intervalMinutes)));
    }

    /**
     * 使用已保存项目配置检查上游版本。
     *
     * @param id 项目标识
     * @return 当前候选及固定提交
     */
    @PostMapping("/{id}/candidate")
    public Result<UpstreamCandidateVo> candidate(@PathVariable String id) {
        return ResultUtils.success(UpstreamCandidateVo.from(projects.check(id)));
    }

    /**
     * 返回最近一次成功检测，不访问上游。
     *
     * @param id 项目标识
     * @return 已保存结果，暂无记录时数据为空
     */
    @GetMapping("/{id}/candidate")
    public Result<UpstreamCandidateVo> latestCandidate(@PathVariable String id) {
        UpstreamCheckDto result = projects.latestCheck(id);
        return ResultUtils.success(result == null ? null : UpstreamCandidateVo.from(result));
    }

    /**
     * 查询项目近期检测失败记录。
     *
     * @param id 项目标识
     * @return 失败历史
     */
    @GetMapping("/{id}/failures")
    public Result<List<UpstreamFailureVo>> failures(@PathVariable String id) {
        return ResultUtils.success(projects
                .recentFailures(id)
                .stream()
                .map(UpstreamFailureVo::from)
                .toList());
    }

    /**
     * 导入已确认的正式发行版附件。
     *
     * @param id 项目标识
     * @param asset 已预览的候选和附件
     * @return 草稿或重复上传的已有安装包
     * @throws Exception 下载和写入失败时抛出
     */
    // prettier-ignore
    @PostMapping("/{id}/import")
    public Result<SpkArtifactVo> importAsset(@PathVariable String id
            , @RequestBody UpstreamAssetImportRequest asset) throws Exception {
        return ResultUtils.success(SpkArtifactVo.from(imports.importAsset(id, asset.commitSha(), asset.name(), asset.digest())));
    }
}
