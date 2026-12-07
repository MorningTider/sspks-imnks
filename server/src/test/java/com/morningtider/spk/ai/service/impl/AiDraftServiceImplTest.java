package com.morningtider.spk.ai.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.component.AiMcpClient.Tool;
import com.morningtider.spk.ai.service.AiDraftService;
import com.morningtider.spk.ai.service.AiWorkspaceService.Skill;
import com.morningtider.spk.ai.service.AiWorkspaceService.ToolChoice;
import com.morningtider.spk.build.service.impl.BuildScriptSyntaxServiceImpl;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AiDraftServiceImplTest {

    @Test
    void routesAnAuthorizedToolAndSyntaxChecksTheReturnedScript() {
        AiDraftServiceImpl drafts = new AiDraftServiceImpl();
        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> messages = new ArrayList<>();
        List<ToolChoice> invoked = new ArrayList<>();
        ReflectionTestUtils.setField(drafts, "mapper", mapper);
        ReflectionTestUtils.setField(drafts,
            "workspace",
            new AiWorkspaceServiceImpl() {
                @Override
                public List<Skill> skills() {
                    return List.of(new Skill("spk-workflow", "built-in fixture", true),
                        new Skill("local-style", "use app root", false));
                }

                @Override
                public List<Tool> enabledTools(String name) {
                    assertEquals("docs", name);
                    return List.of(new Tool("lookup",
                            "Read the manifest",
                            mapper.createObjectNode().put("type", "object")));
                }

                @Override
                public String invoke(ToolChoice choice, JsonNode input) {
                    invoked.add(choice);
                    assertEquals("app", input.path("id").asText());
                    return "manifest result";
                }
            });
        ReflectionTestUtils.setField(drafts,
            "providers",
            new AiProviderServiceImpl() {
                @Override
                public JsonNode chatDraft(String project,
                    String provider,
                    String model,
                    ObjectNode request) {
                    messages.add(request.deepCopy());
                    if (messages.size() == 1) {
                        ObjectNode choice = mapper
                            .createObjectNode()
                            .put("finish_reason", "tool_calls");
                        choice
                            .putObject("message")
                            .putArray("tool_calls")
                            .addObject()
                            .put("id", "call_1")
                            .put("type", "function")
                            .putObject("function")
                            .put("name", "mcp_1")
                            .put("arguments", "{\"id\":\"app\"}");
                        return choice;
                    }
                    return mapper
                        .createObjectNode()
                        .put("finish_reason", "stop")
                        .set("message",
                            mapper
                                .createObjectNode()
                                .put("content", "{\"code\":\"echo ready\"}"));
                }
            });
        List<String> checked = new ArrayList<>();
        ReflectionTestUtils.setField(drafts,
            "syntax",
            new BuildScriptSyntaxServiceImpl() {
                @Override
                public void requireValid(String runtime, String code) {
                    assertEquals("shell", runtime);
                    checked.add(code);
                }
            });
        AiDraftService.Script result = drafts.script(new AiDraftService.Request("project",
                "fixture",
                "model",
                "Check the app manifest",
                "shell",
                null,
                List.of("local-style"),
                List.of("docs")));
        assertEquals(List.of(new ToolChoice("docs", "lookup")), invoked);
        assertEquals(List.of("echo ready"), checked);
        assertEquals("echo ready", result.code());
        assertEquals(List.of("docs/lookup"), result.toolsUsed());
        assertTrue(messages
                .getFirst()
                .path("messages")
                .path(0)
                .path("content")
                .asText()
                .contains("use app root"));
        assertEquals("manifest result",
            messages.getLast().path("messages").path(3).path("content").asText());
    }
}
