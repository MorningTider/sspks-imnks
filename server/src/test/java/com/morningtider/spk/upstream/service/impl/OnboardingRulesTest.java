package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Contract;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 校验节点库规则的文件边界、工作目录和 Worker 脚本转换。
 */
class OnboardingRulesTest {

    private static final String IMAGE = "sha256:" + "1".repeat(64);
    private static final String RULE = """
    {"matchFiles":[".builder","build/config"],"architecture":"armv8",
     "artifactPath":"dist","dataDirectory":null,"startCommand":"./dist/start",
     "readyCommand":"test -s /tmp/ready","port":65535}
    """;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void requiresAllPathsBeneathTheSameDirectoryAndPreservesThePythonProgram() throws Exception {
        BuildScriptDto python = new BuildScriptDto(IMAGE,
            "src",
            "print('ok')",
            "python");
        UpstreamWorkflowNodeTemplateDto node =
            new UpstreamWorkflowNodeTemplateDto("id",
                "Build",
                python,
                contract(RULE));
        assertTrue(OnboardingRules.match(Set.of("src/.builder", "build/config"),
                node).isEmpty());
        assertTrue(OnboardingRules.match(Set.of("src/.builder", "src/build/CONFIG"),
                node).isEmpty());
        OnboardingMatch match = OnboardingRules.match(Set.of("src/.builder", "src/build/config"),
            node).orElseThrow();
        assertEquals("shell", match.script().runtime());
        assertEquals(IMAGE, match.script().image());
        assertTrue(match
                .script()
                .command()
                .contains("exec python3 - <<'SPK_PYTHON_SOURCE'"));
        assertTrue(match.script().command().contains(python.command()));
        assertEquals("data", match.onboarding().dataDirectory());
    }

    @Test
    void ignoresLegacyAndExplicitlyDisabledTemplates() throws Exception {
        BuildScriptDto script = new BuildScriptDto(IMAGE, ".", "mkdir dist");
        Set<String> files = Set.of(".builder", "build/config");
        for (String definition : List.of("{}", "{\"onboarding\":null}")) {
            Contract saved = json.readValue(definition, Contract.class);
            assertFalse(json.writeValueAsString(saved).contains("onboarding"));
            assertTrue(OnboardingRules.match(files,
                    new UpstreamWorkflowNodeTemplateDto("id",
                        "Build",
                        script,
                        saved)).isEmpty());
        }
        assertTrue(OnboardingRules.match(files,
                new UpstreamWorkflowNodeTemplateDto("id", "Build", script, null)).isEmpty());
        assertTrue(OnboardingRules.match(files,
                new UpstreamWorkflowNodeTemplateDto("id",
                    "Build",
                    script,
                    contract(RULE))).isPresent());
    }

    @Test
    void rejectsMalformedOrNonStandaloneContracts() throws Exception {
        BuildScriptDto script = new BuildScriptDto(IMAGE, ".", "mkdir dist");
        for (String field : List.of("\"matchFiles\":null",
            "\"matchFiles\":[null]",
            "\"matchFiles\":[]",
            "\"matchFiles\":[\"a\",\"a\"]",
            "\"matchFiles\":[\"a\",\"b\",\"c\",\"d\",\"e\"]",
            "\"matchFiles\":[\"a//b\"]",
            "\"matchFiles\":[\"../foo\"]",
            "\"matchFiles\":[\".git/config\"]",
            "\"matchFiles\":[\"*.json\"]",
            "\"architecture\":null",
            "\"architecture\":\"any\"",
            "\"artifactPath\":\"/etc\"",
            "\"artifactPath\":\"build/../target\"",
            "\"startCommand\":null",
            "\"startCommand\":\"exec\"",
            "\"readyCommand\":\"true\\ntrue\"",
            "\"port\":0",
            "\"port\":65536",
            "\"dataDirectory\":\"../shared\"",
            "\"dependencyArchiveSha256\":\"invalid\"")) {
            ObjectNode rule = (ObjectNode) json.readTree(RULE);
            rule.setAll((ObjectNode) json.readTree("{" + field + "}"));
            Contract invalid = contract(rule.toString());
            assertThrows(UpstreamException.class,
                () -> OnboardingRules.workerScript(script, invalid),
                field);
        }
        for (String binding : List.of("\"inputs\":[{}]",
            "\"outputs\":[{}]",
            "\"defaults\":{\"n\":1}",
            "\"fileInputs\":[\"data\"]",
            "\"fileOutput\":true")) {
            Contract invalid = json.readValue("{" + binding + ",\"onboarding\":" + RULE + "}",
                Contract.class);
            assertThrows(UpstreamException.class,
                () -> OnboardingRules.workerScript(script, invalid),
                binding);
        }
        assertThrows(JsonProcessingException.class, () ->
            contract(RULE.replace("65535", "80.2")));
    }

    @Test
    void rejectsMutableImagesAndUnsafeNpmNamesEvenOnRead() throws Exception {
        Contract valid = contract(RULE);
        for (BuildScriptDto script : List.of(new BuildScriptDto("example/tool:latest", ".", "echo hi"),
            new BuildScriptDto(IMAGE, ".", "build' ; echo '", "npm"),
            new BuildScriptDto(IMAGE, ".", "--help", "npm"),
            new BuildScriptDto(IMAGE, ".", "x".repeat(16384), "python"))) {
            assertThrows(BuildException.class, () ->
                OnboardingRules.workerScript(script, valid));
        }
        assertThrows(UpstreamException.class, () ->
            OnboardingRules.workerScript(new BuildScriptDto(IMAGE, "src/./app", "mkdir dist"),
                valid));
    }

    private Contract contract(String rule) throws JsonProcessingException {
        return json.readValue("{\"onboarding\":" + rule + "}", Contract.class);
    }
}
