package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.service.UpstreamWorkflowNodeTemplateService;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowNodeTemplateVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 编辑工作台所有项目共用的自定义节点库。
 */
@RestController
@RequestMapping("/api/admin/upstream/workflow-node-types")
public class UpstreamWorkflowNodeTemplateController {

    @Resource
    private UpstreamWorkflowNodeTemplateService templates;

    /**
     * 读取节点库。
     *
     * @return 工作台可用的自定义节点
     */
    @GetMapping
    public Result<List<UpstreamWorkflowNodeTemplateVo>> list() {
        return ResultUtils.success(templates
                .list()
                .stream()
                .map(UpstreamWorkflowNodeTemplateVo::from)
                .toList());
    }

    /**
     * 新建自定义节点。
     *
     * @param node 节点名称和脚本
     * @return 已保存的节点信息
     */
    @PostMapping
    public Result<UpstreamWorkflowNodeTemplateVo> create(@RequestBody UpstreamWorkflowNodeTemplateVo node) {
        return ResultUtils.success(UpstreamWorkflowNodeTemplateVo.from(templates.save(node.toDraft(null))));
    }

    /**
     * 更新节点库中的配置。
     *
     * @param id 节点库标识
     * @param node 更新后的参数
     * @return 已更新的节点信息
     */
    @PutMapping("/{id}")
    public Result<UpstreamWorkflowNodeTemplateVo> update(@PathVariable String id,
        @RequestBody UpstreamWorkflowNodeTemplateVo node) {
        return ResultUtils.success(UpstreamWorkflowNodeTemplateVo.from(templates.save(node.toDraft(id))));
    }

    /**
     * 删除节点库中的自定义节点。
     *
     * @param id 节点库标识
     * @return 删除结果
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        templates.delete(id);
        return ResultUtils.success();
    }
}
