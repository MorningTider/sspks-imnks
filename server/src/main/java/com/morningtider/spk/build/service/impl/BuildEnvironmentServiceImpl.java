package com.morningtider.spk.build.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildEnvironmentMapper;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.RunnerDirectory;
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

    @Resource
    private RunnerDirectory directory;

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
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        boolean automatic = catalog != null && catalog.autoResolve();
        if (catalog != null &&
            ((automatic && !catalog.trialBuild()) ||
                (catalog.adaptDockerfile() &&
                    (!automatic || !catalog.allowUpgrade())))) throw invalid();
        List<String> allowed = plan.candidates();
        if (allowed == null ||
            allowed.size() > 32 ||
            allowed
                .stream()
                .anyMatch(id -> id == null || !IMAGE.matcher(id).matches()) ||
            new HashSet<>(allowed).size() != allowed.size() ||
            allowed.contains(plan.baseImage()) ||
            (plan.enabled() &&
                ((allowed.isEmpty() && !automatic) ||
                    plan.baseImage().isEmpty())) ||
            (!plan.baseImage().isEmpty() &&
                !IMAGE.matcher(plan.baseImage()).matches())) throw invalid();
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
            (!plan.catalog().resolved().isEmpty() ||
                plan.catalog().scope() != null)) throw invalid();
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
        if (plan.enabled() &&
            plan.catalog() != null &&
            plan.catalog().autoResolve()) directory.start(false);
        return read(project);
    }

    @Override
    public void freeze(String task, BuildEnvironmentPlan plan) {
        validate(plan);
        if (!plan.enabled()) return;
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        if (catalog != null && catalog.autoResolve()) {
            RunnerDirectory.Frozen frozen = directory.freeze(mapper.target(task));
            plan = withCatalog(plan,
                catalog.snapshot(catalog.sources(),
                    frozen.rows(),
                    frozen.scope()));
        }
        mapper.freeze(task, encode(plan));
    }

    @Override
    public BuildEnvironmentPlan forTask(String task) {
        String saved = mapper.forTask(task);
        if (saved == null) return null;
        BuildEnvironmentPlan plan = decode(saved);
        BuildEnvironmentPlan.Catalog catalog = plan.catalog();
        if (catalog == null) return plan;
        boolean active = settings.operations().toolchainPublicEnabled();
        Map<String, String> permitted =
            active &&
            catalog.sources().values().stream().allMatch(images::allowed)
                ? catalog.sources()
                : Map.of();
        boolean current =
            active &&
            catalog.autoResolve() &&
            directory.current(catalog.scope());
        return withCatalog(plan,
            catalog.snapshot(permitted,
                current ? catalog.resolved() : List.of(),
                current ? catalog.scope() : null));
    }

    private static BuildEnvironmentPlan withCatalog(BuildEnvironmentPlan plan,
        BuildEnvironmentPlan.Catalog catalog) {
        return new BuildEnvironmentPlan(plan.revision(),
            plan.enabled(),
            plan.baseImage(),
            plan.candidates(),
            plan.generate(),
            catalog);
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
