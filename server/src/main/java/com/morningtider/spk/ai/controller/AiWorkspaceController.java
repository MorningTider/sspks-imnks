package com.morningtider.spk.ai.controller;

import com.morningtider.spk.ai.component.AiMcpClient.Tool;
import com.morningtider.spk.ai.service.AiDraftService;
import com.morningtider.spk.ai.service.AiWorkspaceService;
import com.morningtider.spk.ai.service.AiWorkspaceService.McpServer;
import com.morningtider.spk.ai.service.AiWorkspaceService.McpSettings;
import com.morningtider.spk.ai.service.AiWorkspaceService.Skill;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** AI 生成、MCP 和 Skill 的管理员接口。 */
@RestController
@RequestMapping("/api/admin/ai")
public class AiWorkspaceController {

    @Resource
    private AiWorkspaceService workspace;

    @Resource
    private AiDraftService drafts;

    /** 列出 MCP 配置及凭证状态。 */
    @GetMapping("/mcp")
    public Result<List<McpServer>> servers() {
        return ResultUtils.success(workspace.servers());
    }

    /** 探测草稿服务可供授权的只读工具。 */
    @PostMapping("/mcp/discover")
    public Result<List<Tool>> discover(@RequestParam(required = false) String name,
        @RequestBody McpSettings settings) {
        return ResultUtils.success(workspace.discover(name, settings));
    }

    /** 保存 MCP 配置。 */
    @PutMapping("/mcp/{name}")
    public Result<McpServer> save(@PathVariable String name,
        @RequestBody McpSettings settings) {
        return ResultUtils.success(workspace.saveServer(name, settings));
    }

    /** 删除 MCP 配置。 */
    @DeleteMapping("/mcp/{name}")
    public Result<Void> delete(@PathVariable String name) {
        workspace.deleteServer(name);
        return ResultUtils.success();
    }

    /** 列出内置 Skill 和补充 Skill。 */
    @GetMapping("/skills")
    public Result<List<Skill>> skills() {
        return ResultUtils.success(workspace.skills());
    }

    /** 保存补充 Skill。 */
    @PutMapping("/skills/{name}")
    public Result<Skill> saveSkill(@PathVariable String name,
        @RequestBody SkillRequest request) {
        return ResultUtils.success(workspace.saveSkill(name, request.instructions()));
    }

    /** 删除补充 Skill。 */
    @DeleteMapping("/skills/{name}")
    public Result<Void> deleteSkill(@PathVariable String name) {
        workspace.deleteSkill(name);
        return ResultUtils.success();
    }

    /** 生成脚本草稿并检查语法。 */
    @PostMapping("/drafts/script")
    public Result<AiDraftService.Script> script(@RequestBody AiDraftService.Request request) {
        return ResultUtils.success(drafts.script(request));
    }

    /** 生成画布草稿并预检。 */
    @PostMapping("/drafts/workflow")
    public Result<WorkflowDraft> workflow(@RequestBody AiDraftService.Request request) {
        AiDraftService.Workflow result = drafts.workflow(request);
        return ResultUtils.success(new WorkflowDraft(result.configuration() == null
                    ? null
                    : UpstreamWorkflowVo.from(result.configuration()),
                result.missing(),
                result.validationError(),
                result.toolsUsed()));
    }

    /** 补充 Skill 的编辑请求。 */
    public record SkillRequest(String instructions) {}

    /** 已校验的候选画布及未满足的配置项。 */
    public record WorkflowDraft(UpstreamWorkflowVo configuration,
        List<String> missing,
        String validationError,
        List<String> toolsUsed) {}
}
