package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.service.ResourceFetchService;
import com.morningtider.spk.platform.vo.ResourceFetchPolicyVo;
import com.morningtider.spk.platform.vo.ResourceFetchRequest;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理平台、项目和节点的资源拉取策略。
 */
@RestController
@RequestMapping("/api/admin/platform/settings/resource-fetch")
public class ResourceFetchController {

    @Resource
    private ResourceFetchService resourceFetchService;

    /**
     * 查看指定范围的覆盖、继承和最终生效值。
     *
     * @param projectId 项目标识，可空
     * @param nodeId 节点标识，可空
     * @return 策略视图
     */
    @GetMapping
    public Result<ResourceFetchPolicyVo> read(@RequestParam(required = false) String projectId,
        @RequestParam(required = false) String nodeId) {
        return ResultUtils.success(ResourceFetchPolicyVo.from(resourceFetchService.read(projectId, nodeId)));
    }

    /**
     * 替换当前范围的显式配置，未提交的字段恢复继承。
     *
     * @param projectId 项目标识，可空
     * @param nodeId 节点标识，可空
     * @param request 指定范围内的显式设置
     * @return 保存后的策略视图
     */
    @PutMapping
    public Result<ResourceFetchPolicyVo> save(@RequestParam(required = false) String projectId,
        @RequestParam(required = false) String nodeId,
        @Valid @RequestBody ResourceFetchRequest request) {
        return ResultUtils.success(ResourceFetchPolicyVo.from(resourceFetchService.save(projectId, nodeId, request.settings())));
    }
}
