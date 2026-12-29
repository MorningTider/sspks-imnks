package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.LanguageRuleMapper;
import com.morningtider.spk.build.mapper.LanguageRuleMapper.Row;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 将平台规则叠加到受信目录，公共仓库、执行器和下载校验不接受项目覆盖。 */
@Component
public class LanguageRules {

    @Resource
    private LanguageRuleMapper records;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private PlatformSettingsService settings;

    /** 单一模板的识别与匹配策略。空标记沿用默认值。 */
    public record Rule(String template,
        boolean enabled,
        List<List<String>> markers,
        String constraint,
        String preset) {}

    /** 乐观锁保护的批量编辑。 */
    public record Change(long revision, List<Rule> rules) {}

    /** 可编辑的规则、默认目录与可选预设名称。 */
    public record View(long revision,
        List<Rule> rules,
        Map<String, ToolchainDefinitions.Definition> defaults,
        List<String> presets) {}

    /** 读取有效规则及可选的环境预设，不返回镜像访问凭据。 */
    public View view() {
        Row row = records.current();
        return new View(row == null ? 0 : row.revision(),
            read(row),
            ToolchainDefinitions.BUILTINS,
            settings
                .automation()
                .environments()
                .stream()
                .filter(LanguageRules::locked)
                .map(Environment::name)
                .toList());
    }

    private static boolean locked(Environment environment) {
        return (environment.platform() != null &&
            !environment.platform().isBlank() &&
            environment.tools() != null &&
            !environment.tools().isEmpty() &&
            (environment.dependency() == null ||
                environment.dependency().isBlank()));
    }

    private List<Rule> read(Row row) {
        if (row == null) return List.of();
        try {
            return mapper.readValue(row.rulesJson(),
                new TypeReference<List<Rule>>() {});
        } catch (JsonProcessingException error) {
            throw invalid();
        }
    }

    /** 每次识别读取同一份策略快照，保持管理员指定顺序。 */
    public Map<String, Rule> current() {
        Map<String, Rule> result = new LinkedHashMap<>();
        for (Rule rule : read(records.current()))
            result.put(rule.template(), rule);
        return result;
    }

    /**
     * 校验标记、版本及镜像工具映射后保存修订。
     *
     * @param change 已读取修订和编辑结果
     * @param actor 操作人
     * @return 保存后的规则
     */
    public View save(Change change, String actor) {
        if (change.rules() == null ||
            change.rules().size() > 48 ||
            change.revision() < 0 ||
            change.revision() == Long.MAX_VALUE) throw invalid();
        List<Environment> environments = settings.automation().environments();
        Map<String, Rule> distinct = new LinkedHashMap<>();
        for (Rule rule : change.rules()) {
            if (rule == null ||
                rule.template() == null ||
                distinct.put(rule.template(), rule) != null ||
                rule.markers() == null ||
                rule.markers().size() > 8 ||
                rule.constraint() == null ||
                rule.constraint().isBlank() ||
                rule.constraint().length() > 120 ||
                !ToolVersions.supported(rule.constraint()) ||
                rule.preset() == null ||
                rule.preset().length() > 48) throw invalid();
            ToolchainDefinitions.Definition definition =
                ToolchainDefinitions.find(rule.template());
            if (definition == null ||
                (ToolchainDefinitions.managed(rule.template()) &&
                    (rule.markers().isEmpty() || rule.preset().isBlank()))) throw invalid();
            for (List<String> group : rule.markers()) {
                if (group == null ||
                    group.isEmpty() ||
                    group.size() > 4 ||
                    group
                        .stream()
                        .anyMatch(name ->
                                name == null ||
                                !name.matches("(?:\\*\\.)?[A-Za-z0-9._-]{1,80}") ||
                                name.equals(".") ||
                                name.equals(".."))) throw invalid();
            }
            if (rule.enabled() &&
                !rule.preset().isEmpty() &&
                environments
                    .stream()
                    .noneMatch(environment ->
                            locked(environment) &&
                            rule.preset().equals(environment.name()) &&
                            definition
                                .executor()
                                .equals(environment.executor()) &&
                            ToolVersions.matchesLock(rule.template(),
                                environment.tools().get(definition.primary()),
                                rule.constraint()) &&
                            environment
                                .tools()
                                .keySet()
                                .containsAll(definition.required()))) throw invalid();
        }
        try {
            Row row = new Row(change.revision() + 1,
                mapper.writeValueAsString(change.rules()),
                actor,
                System.currentTimeMillis());
            if (records.append(row) != 1) throw new BuildException(BuildErrorCode.LANGUAGE_RULE_CHANGED);
            return view();
        } catch (JsonProcessingException error) {
            throw invalid();
        }
    }

    /**
     * 新修订的工具锁须满足当前规则，一次保存只读取一份预设清单。
     *
     * @param step 已校验锁格式的步骤
     * @param preferences 当前生效规则
     * @param environments 同一事务读取的环境
     */
    public static void requirePin(BuildPipelineStageDto step,
        Map<String, Rule> preferences,
        List<Environment> environments) {
        String name = ToolchainCatalog.sourceTemplate(step);
        Rule preference = preferences.get(name);
        if (preference == null && ToolchainDefinitions.managed(name)) throw invalid();
        if (preference != null) {
            String primary = ToolchainDefinitions.find(name).primary();
            String pinned = ToolchainCatalog.versions(step.toolchainLock()).get(primary);
            if (!preference.enabled() ||
                !ToolVersions.matchesLock(name, pinned, preference.constraint())) throw invalid();
            if (!preference.preset().isBlank()) {
                if (!ToolchainCatalog.usesPreset(step)) throw invalid();
                environments = environments
                    .stream()
                    .filter(item -> item.name().equals(preference.preset()))
                    .toList();
            }
        }
        if (ToolchainCatalog.usesPreset(step) &&
            !ToolchainCatalog.presetExists(step, environments)) throw new BuildException(BuildErrorCode.TOOLCHAIN_PRESET_MISSING);
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.LANGUAGE_RULE_INVALID);
    }
}
