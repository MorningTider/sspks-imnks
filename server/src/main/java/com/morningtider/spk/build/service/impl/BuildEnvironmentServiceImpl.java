package com.morningtider.spk.build.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildEnvironmentMapper;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 按项目记录不可变的镜像 ID，远端取件须另行核对部署允许的仓库和清单摘要。 */
@Service
public class BuildEnvironmentServiceImpl implements BuildEnvironmentService {

    private static final Pattern IMAGE = Pattern.compile("sha256:[a-f0-9]{64}");

    @Resource
    private BuildEnvironmentMapper mapper;

    @Resource
    private ObjectMapper json;

    @Resource
    private BuildImageService images;

    @Resource
    private PlatformSettingsService settings;

    private static final Set<String> KNOWN = Set.of("bash buildx bun cargo cc clang clangxx cmake composer cxx dart deno docker dotnet gcc git go gradle gxx java jdk kotlin lua make maven node npm npx perl php pip pip3 pnpm poetry python python_cmd ruby rust scala swift swiftc uv yarn zig python3 nodejs golang rustc javac g++ clang++ c++ mvn kotlinc scalac".split(" "));
    private static final Pattern TOOL = Pattern.compile("(?:(?:lib|tool):)?[a-z][a-z0-9_+.\\-]{0,47}");
    private static final Pattern RANGE = Pattern.compile("[0-9vV<>=.,|~^*xX +!-]{1,160}");

    @Override
    public BuildEnvironmentPlan read(String project) {
        if (!mapper.exists(project)) throw new BuildException(BuildErrorCode.ENVIRONMENT_PROJECT_MISSING);
        String saved = mapper.read(project);
        return saved == null ? BuildEnvironmentPlan.disabled() : decode(saved);
    }

    private void validate(BuildEnvironmentPlan plan) {
        if (plan == null ||
            plan.baseImage() == null ||
            plan.revision() < 0 ||
            plan.revision() == Long.MAX_VALUE) throw invalid();
        List<String> allowed = plan.candidates();
        if (allowed == null ||
            allowed.size() > 32 ||
            allowed
                .stream()
                .anyMatch(id -> id == null || !IMAGE.matcher(id).matches()) ||
            new HashSet<>(allowed).size() != allowed.size() ||
            allowed.contains(plan.baseImage()) ||
            (plan.enabled() &&
                (allowed.isEmpty() || plan.baseImage().isEmpty())) ||
            (!plan.baseImage().isEmpty() &&
                !IMAGE.matcher(plan.baseImage()).matches())) throw invalid();
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        if (catalog == null) return;
        if (!allowed.containsAll(catalog.sources().keySet()) ||
            catalog.requirements().size() > 32) throw invalid();
        for (Map.Entry<String, String> entry : catalog
            .requirements()
            .entrySet()) {
            if ((!entry.getKey().contains(":") &&
                    !KNOWN.contains(entry.getKey())) ||
                !TOOL.matcher(entry.getKey()).matches() ||
                entry.getValue() == null ||
                entry.getValue().isBlank() ||
                !RANGE.matcher(entry.getValue()).matches()) throw invalid();
        }
        for (String source : catalog.sources().values()) {
            if (source == null ||
                source.length() > 512 ||
                !source.contains("@sha256:")) throw invalid();
        }
    }

    @Override
    @Transactional
    public BuildEnvironmentPlan save(String project,
        BuildEnvironmentPlan plan,
        String actor) {
        validate(plan);
        if (plan.catalog() != null &&
            plan
                .catalog()
                .sources()
                .values()
                .stream()
                .anyMatch(s -> !images.allowed(s))) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_REFERENCE_FORBIDDEN);
        }
        if (read(project).revision() != plan.revision() ||
            mapper.save(project,
                plan,
                encode(plan.catalog() == null
                        ? plan.candidates()
                        : Map.of("ids",
                              plan.candidates(),
                              "catalog",
                              plan.catalog())),
                actor,
                System.currentTimeMillis()) != 1) {
            throw new BuildException(BuildErrorCode.ENVIRONMENT_CHANGED);
        }
        return read(project);
    }

    @Override
    public void freeze(String task, BuildEnvironmentPlan plan) {
        validate(plan);
        if (plan.enabled()) mapper.freeze(task, encode(plan));
    }

    @Override
    public BuildEnvironmentPlan forTask(String task) {
        String saved = mapper.forTask(task);
        if (saved == null) return null;
        BuildEnvironmentPlan plan = decode(saved);
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        if (catalog == null || catalog.sources().isEmpty()) return plan;
        // 冻结后撤销的远程取件权限立即生效，已批准的本地 ID 和原有版本锁仍然有效。
        if (settings.operations().toolchainPublicEnabled() &&
            catalog.sources().values().stream().allMatch(images::allowed)) return plan;
        return new BuildEnvironmentPlan(plan.revision(),
            plan.enabled(),
            plan.baseImage(),
            plan.candidates(),
            plan.generate(),
            new BuildEnvironmentPlan.Catalog(Map.of(),
                catalog.requirements(),
                catalog.allowUpgrade()));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new BuildException(BuildErrorCode.ENVIRONMENT_INVALID, error);
        }
    }

    private BuildEnvironmentPlan decode(String value) {
        try {
            BuildEnvironmentPlan plan = json.readValue(value,
                BuildEnvironmentPlan.class);
            validate(plan);
            return plan;
        } catch (JsonProcessingException error) {
            throw new BuildException(BuildErrorCode.ENVIRONMENT_INVALID, error);
        }
    }

    private BuildException invalid() {
        return new BuildException(BuildErrorCode.ENVIRONMENT_INVALID);
    }
}
