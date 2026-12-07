package com.morningtider.spk.ai.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.component.AiMcpClient;
import com.morningtider.spk.ai.component.AiMcpClient.Tool;
import com.morningtider.spk.ai.entity.AiMcpServerDo;
import com.morningtider.spk.ai.entity.AiSkillDo;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.ai.mapper.AiMcpServerMapper;
import com.morningtider.spk.ai.mapper.AiSkillMapper;
import com.morningtider.spk.ai.service.AiWorkspaceService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 维护 AI 生成助手的工具授权和说明。 */
@Service
public class AiWorkspaceServiceImpl implements AiWorkspaceService {

    public static final String BUILT_IN_SKILL = "spk-workflow";

    @Resource
    private AiMcpServerMapper serverMapper;

    @Resource
    private AiSkillMapper skillMapper;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private AiMcpClient mcp;

    @Value("${SPK_AI_MASTER_KEY:}")
    private String masterKey;

    @Override
    public List<McpServer> servers() {
        return serverMapper
            .selectList(null)
            .stream()
            .map(this::server)
            .sorted(Comparator.comparing(McpServer::name))
            .toList();
    }

    @Override
    @Transactional
    public McpServer saveServer(String name, McpSettings settings) {
        requireName(name, AiErrorCode.AI_MCP_INVALID);
        URI uri = endpoint(settings.endpoint());
        AiMcpServerDo previous = serverMapper.selectById(name);
        String token = token(settings, previous);
        List<String> tools = settings.allowedTools();
        if (tools == null ||
            tools.size() > 32 ||
            tools
                .stream()
                .anyMatch(tool ->
                        tool == null || !tool.matches("[a-zA-Z0-9_.-]{1,100}")) ||
            tools.stream().distinct().count() != tools.size()) {
            throw invalidMcp();
        }
        AiMcpServerDo server = new AiMcpServerDo();
        server.setName(name);
        server.setEndpoint(uri.toASCIIString());
        if (token != null) {
            server.setEncryptedToken(settings.token() == null && previous != null
                    ? previous.getEncryptedToken()
                    : encryptor().encrypt(token));
        }
        server.setAllowedTools(mapper.valueToTree(tools).toString());
        if (previous == null) serverMapper.insert(server);
        else serverMapper.updateById(server);
        return server(server);
    }

    @Override
    public void deleteServer(String name) {
        serverMapper.deleteById(name);
    }

    @Override
    public List<Tool> discover(String name, McpSettings settings) {
        AiMcpServerDo saved =
            name == null || name.isBlank()
                ? null
                : serverMapper.selectById(name);
        return mcp.tools(endpoint(settings.endpoint()), token(settings, saved));
    }

    @Override
    public List<Tool> enabledTools(String name) {
        AiMcpServerDo config = requireServer(name);
        return enabledTools(config);
    }

    @Override
    public String invoke(ToolChoice choice, JsonNode arguments) {
        AiMcpServerDo config = requireServer(choice.server());
        URI endpoint = endpoint(config.getEndpoint());
        String token = decrypt(config);
        if (!allowed(config).contains(choice.tool())) throw invalidMcp();
        return mcp.call(endpoint, token, choice.tool(), arguments);
    }

    private List<Tool> enabledTools(AiMcpServerDo config) {
        List<String> allowed = allowed(config);
        if (allowed.isEmpty()) return List.of();
        return mcp
            .tools(endpoint(config.getEndpoint()), decrypt(config))
            .stream()
            .filter(tool -> allowed.contains(tool.name()))
            .toList();
    }

    @Override
    public List<Skill> skills() {
        List<Skill> all = new ArrayList<>();
        try {
            all.add(new Skill(BUILT_IN_SKILL,
                    new ClassPathResource("skills/spk-workflow/SKILL.md").getContentAsString(StandardCharsets.UTF_8),
                    true));
        } catch (IOException exception) {
            throw new AiException(AiErrorCode.AI_SKILL_INVALID);
        }
        skillMapper
            .selectList(null)
            .stream()
            .map(row -> new Skill(row.getName(), row.getInstructions(), false))
            .sorted(Comparator.comparing(Skill::name))
            .forEach(all::add);
        return List.copyOf(all);
    }

    @Override
    @Transactional
    public Skill saveSkill(String name, String instructions) {
        requireName(name, AiErrorCode.AI_SKILL_INVALID);
        if (BUILT_IN_SKILL.equals(name) ||
            instructions == null ||
            instructions.isBlank() ||
            instructions.length() > 12000 ||
            instructions.indexOf(0) >= 0) {
            throw new AiException(AiErrorCode.AI_SKILL_INVALID);
        }
        AiSkillDo row = new AiSkillDo();
        row.setName(name);
        row.setInstructions(instructions.strip());
        if (skillMapper.selectById(name) == null) skillMapper.insert(row);
        else skillMapper.updateById(row);
        return new Skill(name, row.getInstructions(), false);
    }

    @Override
    public void deleteSkill(String name) {
        if (BUILT_IN_SKILL.equals(name)) throw new AiException(AiErrorCode.AI_SKILL_INVALID);
        skillMapper.deleteById(name);
    }

    private URI endpoint(String address) {
        try {
            URI uri = URI.create(address == null ? "" : address);
            if (address != null &&
                address.length() <= 512 &&
                "https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getHost() != null &&
                uri.getRawQuery() == null &&
                uri.getRawFragment() == null &&
                uri.getRawUserInfo() == null) return uri;
        } catch (IllegalArgumentException exception) {
            throw invalidMcp();
        }
        throw invalidMcp();
    }

    private void requireName(String name, AiErrorCode error) {
        if (name == null || !name.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")) throw new AiException(error);
    }

    private AiMcpServerDo requireServer(String name) {
        AiMcpServerDo config =
            name == null ? null : serverMapper.selectById(name);
        if (config == null) throw invalidMcp();
        return config;
    }

    private String token(McpSettings settings, AiMcpServerDo previous) {
        if (settings.token() != null) {
            if (!settings.token().matches("[!-~]{1,1024}")) throw invalidMcp();
            return settings.token();
        }
        if (previous == null || previous.getEncryptedToken() == null) return null;
        if (!previous
                .getEndpoint()
                .equals(endpoint(settings.endpoint()).toASCIIString())) throw invalidMcp();
        return decrypt(previous);
    }

    private String decrypt(AiMcpServerDo config) {
        if (config.getEncryptedToken() == null) return null;
        try {
            return encryptor().decrypt(config.getEncryptedToken());
        } catch (IllegalStateException exception) {
            throw new AiException(AiErrorCode.AI_SECRET_UNAVAILABLE);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) throw new AiException(AiErrorCode.AI_SECRET_UNAVAILABLE);
        return Encryptors.delux(masterKey, "432a27abf8bb10ae");
    }

    private List<String> allowed(AiMcpServerDo config) {
        try {
            return mapper
                .readerForListOf(String.class)
                .readValue(config.getAllowedTools());
        } catch (IOException exception) {
            throw invalidMcp();
        }
    }

    private McpServer server(AiMcpServerDo config) {
        return new McpServer(config.getName(),
            config.getEndpoint(),
            config.getEncryptedToken() != null,
            allowed(config));
    }

    private AiException invalidMcp() {
        return new AiException(AiErrorCode.AI_MCP_INVALID);
    }
}
