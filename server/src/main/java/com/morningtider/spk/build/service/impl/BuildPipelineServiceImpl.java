package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.SpkDependency;
import com.morningtider.spk.build.dto.BuildPackageIconDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildRecipeVersionDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildRecipeVersionDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.build.support.ComposePolicy;
import com.morningtider.spk.build.toolchain.LanguageRules;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.toolchain.ToolchainDefinitions;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamProjectCredentialMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import jakarta.annotation.Resource;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存流水线草稿并为确切修订记录审批。
 */
@Service
public class BuildPipelineServiceImpl implements BuildPipelineService {

    private static final int TEMPLATE_SCHEMA_VERSION = 1;
    private static final int SHELL_STAGE_SCHEMA_VERSION = 2;
    private static final int PYTHON_STAGE_SCHEMA_VERSION = 3;
    private static final Pattern DUPLICATE_EXEC = Pattern.compile("(?m)^[ \\t]*(?:(?:nohup[ \\t]+)?(?:/bin/)?sh[ \\t]+-c[ \\t]+['\"])?exec[ \\t]+exec(?:[ \\t]|$)");
    private static final Pattern COMPOSE_INPUT = Pattern.compile("input:([a-z][a-z0-9-]{0,31})/(.+)");
    private static final Set<String> SCRIPT_EXECUTORS = Set.of("shell",
        "python");
    private static final String TEST_EXECUTOR = "test-shell";
    private static final Set<String> PIPELINE_SCRIPT_EXECUTORS = Set.of("shell",
        "python-script",
        "buildkit-shell",
        TEST_EXECUTOR);
    private static final Set<String> NODE_TEMPLATES = Set.of("npm", "pnpm");
    private static final Pattern NODE_SCRIPT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:._-]{0,63}");
    private static final Pattern RECIPE_KEY = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Set<String> TEMPLATES = Set.of("maven",
        "npm",
        "pnpm",
        "python",
        "compose");

    @Resource
    private BuildPipelineMapper mapper;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private UpstreamProjectCredentialMapper projectCredentials;

    @Resource
    private BuildScriptSyntaxService syntax;

    @Resource
    private PlatformSettingsService policyService;

    @Resource
    private LanguageRules languageRules;

    @Value("${platform.publisher-name}")
    private String publisherName;

    @Value("${platform.repository-base-url}")
    private String publicBaseUrl;

    @Transactional
    @Override
    public BuildPipelineDto create(String projectId,
        BuildPipelineDto request,
        BuildPackageIconDto icon) {
        List<BuildPipelineStageDto> stages = request.stages();
        boolean packageOnly = "package".equals(request.template());
        boolean applicationOnly = "application".equals(request.template());
        BuildPipelineStageDto packageStep =
            request.packageStep() == null
                ? null
                : validateSteps(stages, request.packageStep());
        if (packageStep == null) {
            validateLegacyStages(stages);
        }
        String payloadIcon = request.payloadIconPath();
        if (payloadIcon != null && payloadIcon.isBlank()) {
            payloadIcon = null;
        }
        if (payloadIcon != null &&
            ((!packageOnly && packageStep == null) ||
                applicationOnly ||
                !validPath(payloadIcon) ||
                !payloadIcon.matches("(?i).+[.](png|jpe?g)"))) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        if (icon != null &&
            (!packageOnly || payloadIcon != null || icon.mode() == null)) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        int schemaVersion =
            packageStep == null
                ? legacySchemaVersion(stages)
                : payloadIcon != null
                  ? BuildPipelineDto.PAYLOAD_ICON_SCHEMA_VERSION
                  : stepSchemaVersion(stages);
        boolean buildkit = stages
            .stream()
            .anyMatch(stage -> "buildkit-shell".equals(stage.executor()));
        if (buildkit) {
            schemaVersion = BuildPipelineDto.BUILDKIT_SCHEMA_VERSION;
        }
        if (stages.stream().anyMatch(BuildPipelineStageDto::hasLimits)) {
            if (packageStep == null ||
                stages.stream().anyMatch(s -> !s.validLimits())) throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            schemaVersion =
                schemaVersion == BuildPipelineDto.BUILDKIT_SCHEMA_VERSION
                    ? BuildPipelineDto.LIMITED_BUILDKIT
                    : BuildPipelineDto.LIMITED_STEPS;
        }
        boolean clientTools = stages
            .stream()
            .anyMatch(ToolchainCatalog::usesClientTools);
        boolean publicTools = stages
            .stream()
            .anyMatch(step ->
                    step.autoToolchain() != null &&
                    !ToolchainCatalog.usesClientTools(step) &&
                    !ToolchainCatalog.usesPreset(step));
        boolean hasPresets = stages
            .stream()
            .anyMatch(ToolchainCatalog::usesPreset);
        if (hasPresets && (packageStep == null || clientTools || buildkit)) throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        if (hasPresets || publicTools) {
            Map<String, LanguageRules.Rule> preferences =
                languageRules.current();
            List<Environment> environments = hasPresets
                ? policyService.automation().environments()
                : List.of();
            for (BuildPipelineStageDto step : stages) {
                if (step.autoToolchain() != null &&
                    !ToolchainCatalog.usesClientTools(step)) {
                    LanguageRules.requirePin(step, preferences, environments);
                }
            }
        }
        boolean managedTools = stages
            .stream()
            .anyMatch(step ->
                ToolchainDefinitions.managed(ToolchainCatalog.sourceTemplate(step)));
        if (publicTools || managedTools) {
            if (packageStep == null || buildkit || clientTools) throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            schemaVersion = BuildPipelineDto.AUTOMATIC_TOOLS;
        } else if (clientTools) {
            schemaVersion = buildkit
                ? BuildPipelineDto.BUILDKIT_TOOLS
                : BuildPipelineDto.SCRIPT_TOOLS;
        }
        String template =
            packageStep == null ? request.template() : packageStep.executor();
        String image = packageOnly
            ? "sha256:" + "0".repeat(64)
            : packageStep == null
              ? request.image()
              : packageStep.image();
        String workDirectory =
            packageStep == null
                ? packageOnly
                    ? "."
                    : request.workDirectory()
                : packageStep.workDirectory();
        String artifactPath =
            packageStep == null
                ? packageOnly
                    ? "."
                    : request.artifactPath()
                : packageStep.artifactPath();

        if ((request.schemaVersion() != null &&
                request.schemaVersion() != schemaVersion) ||
            (packageOnly && (packageStep != null || !stages.isEmpty())) ||
            (applicationOnly && packageStep == null) ||
            (packageStep == null &&
                !packageOnly &&
                (template == null ||
                    !TEMPLATES.contains(template) ||
                    !validPath(artifactPath))) ||
            !validImage(image) ||
            !validPath(workDirectory) ||
            (!applicationOnly &&
                (!validText(request.packageInfo()) ||
                    !validText(request.serviceScript())))) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        UpstreamProjectDo project = projects.selectById(projectId);
        if (project == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        String packageInfo = applicationOnly
            ? ""
            : BuildPackageInfo.withAttribution(request.packageInfo(),
                  project,
                  projectCredentials.selectById(projectId) != null,
                  Objects.requireNonNullElse(policyService.automation().runtime().publisher(),
                      publisherName),
                  publicBaseUrl,
                  packageOnly);
        if (!applicationOnly) {
            packageInfo = BuildPackageInfo.withMenu(packageInfo);
            validateDeployment(projectId,
                template,
                artifactPath,
                packageInfo,
                request.serviceScript());
        }
        validateUpgradeScript(request.preUpgrade());
        validateUpgradeScript(request.postUpgrade());
        if (request.upgradePolicy() != null) {
            if (applicationOnly) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            request.upgradePolicy().validate();
            if (request.upgradePolicy().rules() != null &&
                request.upgradePolicy().rules().conflictPackages() != null &&
                request
                    .upgradePolicy()
                    .rules()
                    .conflictPackages()
                    .contains(BuildPackageInfo.inspect(packageInfo).get("package"))) {
                throw new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID);
            }
        } else if (request.cleanupAfterUpgrade() != null) {
            throw new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID);
        }
        BuildPipelineDo revision = new BuildPipelineDo(UUID.randomUUID().toString(),
            projectId,
            template,
            image,
            workDirectory,
            artifactPath,
            packageInfo,
            applicationOnly ? "" : request.serviceScript(),
            null,
            request.preUpgrade(),
            request.postUpgrade(),
            applicationOnly ? null : request.cleanupAfterUpgrade(),
            request.upgradePolicy() == null
                ? null
                : String.join("\n", request.upgradePolicy().paths()),
            request.upgradePolicy() == null
                ? null
                : request.upgradePolicy().healthPort(),
            request.upgradePolicy() == null
                ? null
                : request.upgradePolicy().healthPath(),
            request.upgradePolicy() == null
                ? null
                : request.upgradePolicy().rulesJson(),
            request.packageStep(),
            schemaVersion,
            applicationOnly ? null : packageIcon(project, payloadIcon, icon),
            applicationOnly ? "" : request.packageInfo());
        if (mapper.insertRevision(revision) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        if (revision.upgradePaths() != null) {
            mapper.insertUpgradePolicy(revision);
        }
        if (revision.upgradeRulesJson() != null) {
            mapper.insertUpgradeRules(revision);
        }
        if (revision.cleanupAfterUpgrade() != null) {
            mapper.insertUpgradeCleanup(revision);
        }
        for (int position = 0; position < stages.size(); position++) {
            BuildPipelineStageDto stage = stages.get(position);
            mapper.insertStage(revision.id(), position, stage);
            if (stage.autoToolchain() != null) mapper.insertToolchain(revision.id(),
                position,
                stage);
            if (stage.hasLimits()) mapper.insertLimits(revision.id(),
                position,
                stage);
            if ("buildkit-shell".equals(stage.executor())) {
                mapper.insertBuildkitStage(revision.id(), position);
            }
            if (stage.dependencyArchiveSha256() != null) {
                mapper.insertStageDependency(revision.id(),
                    position,
                    stage.dependencyArchiveSha256());
            }
            if (stage.dependencyInput() != null) {
                mapper.insertStageArchiveInput(revision.id(),
                    position,
                    stage.dependencyInput());
            }
        }
        return BuildPipelineDto.from(revision, stages);
    }

    @Transactional
    @Override
    public BuildPipelineDto approveVerification(String projectId,
        String actor) {
        UpstreamProjectDo project = projects.selectById(projectId);
        if (project == null) throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        if (actor == null ||
            actor.isBlank() ||
            projectCredentials.selectById(projectId) != null ||
            !AutoVerification.supports(project.getRepository(),
                project.getSource())) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_REQUIRED);
        }
        BuildPipelineDo revision = AutoVerification.revision(projectId);
        if (mapper.insertRevision(revision) != 1) throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        mapper.approve(projectId, revision.id(), actor);
        return toDto(mapper.findRevision(projectId, revision.id()));
    }

    @Override
    public List<BuildPipelineDto> list(String projectId) {
        return mapper
            .findRevisions(projectId)
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Transactional
    @Override
    public BuildPipelineDto approve(String projectId, String id, String actor) {
        BuildPipelineDo revision = mapper.findRevision(projectId, id);
        if (revision == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
        }
        if (mapper.pendingReplay(id)) {
            throw new BuildException(BuildErrorCode.BUILD_REPLAY_REQUIRED);
        }
        if (!revision.packageInfo().isBlank()) {
            validateDeployment(projectId,
                revision.template(),
                revision.artifactPath(),
                revision.packageInfo(),
                revision.serviceScript());
        }
        validateUpgradeScript(revision.preUpgrade());
        validateUpgradeScript(revision.postUpgrade());
        List<BuildPipelineStageDto> steps = mapper.findStages(id);
        if (revision.packageStep() == null) {
            validateLegacyStages(steps);
        } else {
            validateSteps(steps, revision.packageStep());
        }
        mapper.approve(projectId, id, actor);
        return toDto(mapper.findRevision(projectId, id));
    }

    private BuildPipelineDto toDto(BuildPipelineDo revision) {
        return BuildPipelineDto.from(revision,
            mapper.findStages(revision.id()));
    }

    @Override
    @Transactional
    public BuildRecipeVersionDto publishRecipe(String recipeKey,
        String projectId,
        String revisionId,
        String actor) {
        if (recipeKey == null || !RECIPE_KEY.matcher(recipeKey).matches()) {
            throw new BuildException(BuildErrorCode.BUILD_RECIPE_KEY_INVALID);
        }
        if (projectId == null || revisionId == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_APPROVAL_REQUIRED);
        }
        BuildPipelineDo revision = mapper.findRevision(projectId, revisionId);
        if (revision != null &&
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(revision.template())) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_REQUIRED);
        }
        mapper.insertRecipeVersion(recipeKey,
            projectId,
            revisionId,
            actor,
            System.currentTimeMillis());
        List<BuildRecipeVersionDo> versions = mapper.findRecipeVersions(recipeKey,
            projectId,
            revisionId);
        if (versions.isEmpty()) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_APPROVAL_REQUIRED);
        }
        return BuildRecipeVersionDto.from(versions.getFirst());
    }

    @Override
    public List<BuildRecipeVersionDto> listRecipes() {
        return mapper
            .findRecipeVersions(null, null, null)
            .stream()
            .map(BuildRecipeVersionDto::from)
            .toList();
    }

    @Override
    public BuildPipelineDto recipeConfiguration(String recipeKey, int version) {
        BuildPipelineDo revision = mapper.findRecipeRevision(recipeKey,
            version);
        if (revision == null) {
            throw new BuildException(BuildErrorCode.BUILD_RECIPE_VERSION_NOT_FOUND);
        }
        return toDto(revision);
    }

    private int legacySchemaVersion(List<BuildPipelineStageDto> stages) {
        if (stages.isEmpty()) {
            return TEMPLATE_SCHEMA_VERSION;
        }
        return stages
            .stream()
            .allMatch(stage -> "shell".equals(stage.executor()))
            ? SHELL_STAGE_SCHEMA_VERSION
            : PYTHON_STAGE_SCHEMA_VERSION;
    }

    private int stepSchemaVersion(List<BuildPipelineStageDto> steps) {
        if (steps
                .stream()
                .anyMatch(step ->
                        NODE_TEMPLATES.contains(step.executor()) &&
                        !step.command().isEmpty())) {
            return BuildPipelineDto.NODE_SCRIPT_SCHEMA_VERSION;
        }
        if (steps
                .stream()
                .anyMatch(step ->
                        step.dependencyArchiveSha256() != null ||
                        step.dependencyInput() != null)) {
            return BuildPipelineDto.DEPENDENCY_ARCHIVE_SCHEMA_VERSION;
        }
        if (steps
                .stream()
                .anyMatch(step -> TEST_EXECUTOR.equals(step.executor()))) {
            return BuildPipelineDto.TEST_STEP_SCHEMA_VERSION;
        }
        return steps
            .stream()
            .anyMatch(step -> step.artifactPath().startsWith("input:"))
            ? BuildPipelineDto.COMPOSE_INPUT_SCHEMA_VERSION
            : BuildPipelineDto.STEP_SCHEMA_VERSION;
    }

    private void validateLegacyStages(List<BuildPipelineStageDto> stages) {
        if (stages.size() > 4) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        for (BuildPipelineStageDto stage : stages) {
            if (!validStage(stage) ||
                !validPath(stage.artifactPath()) ||
                !SCRIPT_EXECUTORS.contains(stage.executor()) ||
                !validScript(stage.command()) ||
                stage.stepKey() != null ||
                stage.dependencyArchiveSha256() != null ||
                stage.dependencyInput() != null ||
                !stage.inputSteps().isEmpty()) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            syntax.requireValid("python".equals(stage.executor()) ? "python" : "shell",
                stage.command());
        }
    }

    private BuildPipelineStageDto validateSteps(List<BuildPipelineStageDto> steps,
        String packageStep) {
        if (steps.isEmpty() || steps.size() > BuildPipelineDto.MAX_STEPS) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        Set<String> seen = new HashSet<>();
        Map<String, BuildPipelineStageDto> outputs = new HashMap<>();
        for (BuildPipelineStageDto step : steps) {
            if (!validStage(step) ||
                !validStepArtifact(step) ||
                (step.dependencyArchiveSha256() != null &&
                    !step.dependencyArchiveSha256().matches("[a-f0-9]{64}")) ||
                (step.dependencyInput() != null &&
                    (step.dependencyArchiveSha256() != null ||
                        !step
                            .dependencyInput()
                            .matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}"))) ||
                step.stepKey() == null ||
                !step.stepKey().matches("[a-z][a-z0-9-]{0,31}") ||
                !seen.add(step.stepKey()) ||
                !outputs.keySet().containsAll(step.inputSteps()) ||
                new HashSet<>(step.inputSteps()).size() !=
                    step.inputSteps().size()) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            if (!validStepCommand(step)) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            if (PIPELINE_SCRIPT_EXECUTORS.contains(step.executor())) {
                syntax.requireValid("python-script".equals(step.executor())
                        ? "python"
                        : "shell",
                    step.command());
            }
            if (!TEST_EXECUTOR.equals(step.executor())) {
                outputs.put(step.stepKey(), step);
            }
        }
        BuildPipelineStageDto selected = outputs.get(packageStep);
        if (selected == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        return selected;
    }

    private boolean validStepCommand(BuildPipelineStageDto step) {
        if (PIPELINE_SCRIPT_EXECUTORS.contains(step.executor())) {
            return validScript(step.command());
        }
        return (TEMPLATES.contains(step.executor()) &&
            (step.command().isEmpty() ||
                (NODE_TEMPLATES.contains(step.executor()) &&
                    NODE_SCRIPT.matcher(step.command()).matches())));
    }

    private boolean validStage(BuildPipelineStageDto stage) {
        return (stage != null &&
            stage.name() != null &&
            !stage.name().isBlank() &&
            stage.name().length() <= 40 &&
            stage.name().matches("[\\p{L}\\p{M}\\p{N} _-]+") &&
            ToolchainCatalog.validPin(stage) &&
            validImage(stage.image()) &&
            validPath(stage.workDirectory()));
    }

    private boolean validStepArtifact(BuildPipelineStageDto step) {
        if (TEST_EXECUTOR.equals(step.executor())) {
            return "".equals(step.artifactPath());
        }
        if (validPath(step.artifactPath())) {
            return true;
        }
        if (!"compose".equals(step.executor()) ||
            step.artifactPath() == null ||
            step.artifactPath().length() > 512) {
            return false;
        }
        Matcher reference = COMPOSE_INPUT.matcher(step.artifactPath());
        return (reference.matches() &&
            step.inputSteps().contains(reference.group(1)) &&
            validPath(reference.group(2)));
    }

    private boolean validScript(String command) {
        return validText(command) && command.indexOf('\r') < 0;
    }

    private boolean validImage(String image) {
        return (image != null &&
            image.length() <= 512 &&
            image.matches("([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}"));
    }

    private String packageIcon(UpstreamProjectDo project,
        String payloadIcon,
        BuildPackageIconDto icon) {
        if (payloadIcon != null) {
            return BuildPipelineDo.PAYLOAD_ICON_PREFIX + payloadIcon;
        }
        if (icon != null) {
            return switch (icon.mode()) {
                case PROJECT -> projectIcon(project);
                case ARCHIVE -> null;
                case UPLOAD -> validateIconUpload(icon.upload());
                case KEEP -> previousIcon(project.getId(), icon.revisionId());
            };
        }
        return projectIcon(project);
    }

    private String validateIconUpload(String upload) {
        ProjectPackageMetadata valid = ProjectPackageMetadataValidator.validate(new ProjectPackageMetadata(null, null, null, null, upload));
        if (valid.iconUpload().isBlank()) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        return BuildPipelineDo.UPLOADED_ICON_PREFIX + valid.iconUpload();
    }

    private String previousIcon(String projectId, String revisionId) {
        BuildPipelineDo previous =
            revisionId == null
                ? null
                : mapper.findRevision(projectId, revisionId);
        if (previous == null ||
            previous.approvedBy() == null ||
            !"package".equals(previous.template()) ||
            previous.packageIcon() == null ||
            previous
                .packageIcon()
                .startsWith(BuildPipelineDo.PAYLOAD_ICON_PREFIX)) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        return previous.packageIcon();
    }

    private String projectIcon(UpstreamProjectDo project) {
        String upload = project.getPackageIconUpload();
        if (upload != null && !upload.isBlank()) {
            return BuildPipelineDo.UPLOADED_ICON_PREFIX + upload;
        }
        String path = project.getPackageIconPath();
        return path == null || path.isBlank() ? null : path;
    }

    private void validateDeployment(String project,
        String template,
        String artifact,
        String packageInfo,
        String serviceScript) {
        Map<String, String> info = validateMetadata(packageInfo, serviceScript);
        if (!"compose".equals(template)) {
            BuildPackageInfo.requireNativeDependencies(packageInfo);
            return;
        }
        if (!"CONTAINER_ALLOWED".equals(projects.deploymentPolicy(project)) ||
            !artifact.matches("(?:.*/)?(?:docker-)?compose[.]ya?ml") ||
            !supportsCompose(info.get("install_dep_packages"))) {
            throw new BuildException(BuildErrorCode.BUILD_COMPOSE_CONFIGURATION_REQUIRED);
        }
    }

    private boolean supportsCompose(String dependencies) {
        try {
            return ComposePolicy.RUNTIME.accepts(SpkDependency.parse(dependencies));
        } catch (IllegalArgumentException invalid) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_DEPENDENCIES_INVALID,
                invalid);
        }
    }

    private Map<String, String> validateMetadata(String packageInfo,
        String serviceScript) {
        Map<String, String> info = BuildPackageInfo.inspect(packageInfo);
        if (info.getOrDefault("description", "").isBlank() ||
            info.getOrDefault("maintainer", "").isBlank() ||
            !DsmCompatibility.supportedMinimum(info.getOrDefault("os_min_ver", ""))) {
            throw new BuildException(BuildErrorCode.BUILD_DSM_INFO_REQUIRED);
        }
        BuildPackageInfo.requireConfiguredTarget(info);
        BuildPackageInfo.validateDsmPresentation(info);
        if (!serviceScript.startsWith("#!/") ||
            serviceScript.indexOf('\r') >= 0 ||
            DUPLICATE_EXEC.matcher(serviceScript).find()) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
        return info;
    }

    private void validateUpgradeScript(String script) {
        if (script != null &&
            (!validText(script) ||
                !script.startsWith("#!/") ||
                script.indexOf('\r') >= 0)) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
        }
    }

    private boolean validPath(String path) {
        return (path != null &&
            path.matches("[A-Za-z0-9_.@/+ -]{1,512}") &&
            !path.startsWith("/") &&
            Arrays.stream(path.split("/")).noneMatch(".."::equals));
    }

    private boolean validText(String text) {
        return (text != null &&
            !text.isBlank() &&
            text.length() <= 16_384 &&
            text.indexOf(0) < 0);
    }
}
