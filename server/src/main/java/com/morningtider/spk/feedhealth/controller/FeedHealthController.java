package com.morningtider.spk.feedhealth.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.feedhealth.service.FeedHealthService;
import com.morningtider.spk.feedhealth.vo.FeedHealthVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已保存第三方源的健康管理，仅允许管理员访问。
 */
@RestController
@RequestMapping("/api/admin/sources/feeds/{id}/health")
public class FeedHealthController {

    @Resource
    private FeedHealthService health;

    /**
     * 只读查询最近报告与巡检设置。
     *
     * @param id 公开套件源标识
     * @return 巡检状态
     */
    @GetMapping
    public Result<FeedHealthVo> get(@PathVariable String id) {
        return ResultUtils.success(FeedHealthVo.from(health.get(id)));
    }

    /**
     * 配置独立巡检计划。
     *
     * @param id 来源标识
     * @param revision 之前读取的修订
     * @param model 完整设备机型标识
     * @param intervalMinutes 间隔分钟数，零表示关闭定时巡检
     * @param budgetMiB 每次完整下载预算，零为抽样，省略时保留原设置
     * @return 新的巡检设置
     */
    @PutMapping
    public Result<FeedHealthVo> save(@PathVariable String id,
        @RequestParam String revision,
        @RequestParam String model,
        @RequestParam int intervalMinutes,
        @RequestParam(required = false) Integer budgetMiB) {
        return ResultUtils.success(FeedHealthVo.from(health.save(id, revision, model, intervalMinutes, budgetMiB)));
    }

    /**
     * 仅对单个已启用来源按当前保存的规则执行巡检。
     *
     * @param id 来源标识
     * @param revision 当前巡检修订
     * @return 新报告
     */
    @PostMapping("/check")
    public Result<FeedHealthVo> check(@PathVariable String id,
        @RequestParam String revision) {
        return ResultUtils.success(FeedHealthVo.from(health.check(id, revision)));
    }
}
