package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.toolchain.LanguageRules;
import com.morningtider.spk.build.toolchain.LanguageRules.Change;
import com.morningtider.spk.build.toolchain.LanguageRules.Rule;
import com.morningtider.spk.build.toolchain.ToolRequirement;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.RecipeGrantDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.BuildLocation;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto.Reuse;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.RecipeGrantService;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

/** 真实 SQLite 修订、工作流快照及 Mapper 读写，外部目录与 Git 使用隔离数据。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-trial-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@Transactional
class AutomaticToolchainFlowTest {

    private static final String IMAGE =
        "docker.io/library/node@sha256:" + "a".repeat(64);
    private static final String LOCK = "linux/amd64;node=22.12.0";
    private static final String COMMIT = "c".repeat(40);
    private static final String INFO = """
    package="fixture"
    version="2.0-1"
    arch="geminilake"
    os_min_ver="7.0-40000"
    description="Fixture"
    maintainer="SPK Platform"
    """;

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private BuildPipelineMapper mapper;

    @Resource
    private WorkflowAdaptation adaptation;

    @Resource
    private WorkflowSnapshots snapshots;

    @MockitoBean
    private UpstreamAnalysisService analysis;

    @MockitoSpyBean
    private ToolchainCatalog tools;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private LanguageRules languages;

    @ParameterizedTest
    @CsvSource({
        "npm,npm,node,22.12.0,npm,package.json",
        "python,python,python,3.12.8,pip,pyproject.toml",
        "pip,shell,python,3.12.8,pip,requirements.txt",
    })
    void previewAndRecheckPermitOnlyUnconstrainedBundledManagers(String template,
        String executor,
        String primary,
        String version,
        String manager,
        String file) {
        Environment env = new Environment("compiler",
            executor,
            "sha256:" + "7".repeat(64),
            null,
            320,
            null,
            null,
            null,
            null,
            null,
            Map.of(primary, version),
            "linux/amd64");
        presets(env);
        Rule rule = new Rule(template, true, List.of(), "*", env.name());
        languages.save(new Change(0, List.of(rule)), "operator");
        Resolution preview = tools.resolve(new ToolchainCatalog.Query(template, env.platform(), List.of()));
        List<ToolRequirement> requirements = ToolDeclarations.inspect(new ObjectMapper(),
            ".",
            List.of(template),
            List.of(file),
            Map.of(file, file.equals("package.json") ? "{}" : ""),
            new ArrayList<>());
        assertEquals(1,
            requirements
                .stream()
                .filter(item ->
                        item.tool().equals(manager) &&
                        item.constraint().equals("*"))
                .count());
        Resolution selected = tools.resolve(new ToolchainCatalog.Query(template, env.platform(), requirements));
        assertEquals(preview.lock(), selected.lock());
        assertEquals("linux/amd64;" + primary + "=" + version, selected.lock());
        BuildPipelineStageDto stage = save("preset:" + template,
            selected.lock(),
            env.image(),
            executor)
            .stages()
            .getFirst();
        assertEquals(preview.lock(), tools.recheck(stage, requirements).lock());

        List<ToolRequirement> explicit = new ArrayList<>(requirements);
        explicit.add(new ToolRequirement(manager, ">=10", file));
        assertThrows(BuildException.class, () ->
            tools.resolve(new ToolchainCatalog.Query(template, env.platform(), explicit)));
        assertThrows(BuildException.class, () ->
            tools.recheck(stage, explicit));
    }

    @Test
    void managedMajorLockMustCoverPlatformAndProjectConstraints() {
        String name = "custom:crystal:long";
        Environment major = compiler("21");
        presets(major);
        Rule narrow = new Rule(name,
            true,
            List.of(List.of("shard.yml")),
            ">=21 <21.1",
            major.name());
        assertThrows(BuildException.class, () ->
            languages.save(new Change(0, List.of(narrow)), "operator"));
        Rule broad = new Rule(name,
            true,
            narrow.markers(),
            ">=21 <22",
            major.name());
        languages.save(new Change(0, List.of(broad)), "operator");
        Resolution preview = tools.resolve(new ToolchainCatalog.Query(name, major.platform(), List.of()));
        BuildPipelineStageDto stage = save("preset:" + name,
            preview.lock(),
            major.image(),
            "shell")
            .stages()
            .getFirst();
        assertEquals("linux/amd64;crystal=21",
            tools.recheck(stage, List.of()).lock());
        List<ToolRequirement> project = List.of(new ToolRequirement("crystal",
                narrow.constraint(),
                ".tool-versions"));
        ToolchainCatalog.Query query = new ToolchainCatalog.Query(name,
            major.platform(),
            project);
        assertThrows(BuildException.class, () -> tools.resolve(query));
        assertThrows(BuildException.class, () -> tools.recheck(stage, project));
        assertThrows(BuildException.class, () ->
            LanguageRules.requirePin(stage,
                Map.of(name, narrow),
                List.of(major)));
        presets(compiler("21.0.5"));
        languages.save(new Change(1, List.of(narrow)), "operator");
        assertEquals("linux/amd64;crystal=21.0.5", tools.resolve(query).lock());
        assertEquals(tools.resolve(query).lock(),
            tools.recheck(stage, project).lock());
    }

    private Environment compiler(String version) {
        return new Environment("compiler",
            "shell",
            "sha256:" + "7".repeat(64),
            null,
            320,
            null,
            null,
            null,
            null,
            null,
            Map.of("crystal", version),
            "linux/amd64");
    }

    @Test
    void managedRuleBindsOneEnvironmentAndShipsOnlyAnApprovedProbe() {
        Environment env = compiler("1.7.3");
        presets(env);
        String name = "custom:crystal:long";
        Rule rule = new Rule(name,
            true,
            List.of(List.of("shard.yml")),
            ">=1 <2",
            "compiler");
        Change change = new Change(0, List.of(rule));
        assertEquals(1, languages.save(change, "operator").revision());
        assertThrows(BuildException.class, () ->
            languages.save(change, "stale"));
        Resolution result = tools.resolve(new ToolchainCatalog.Query(name, "linux/amd64", List.of()));
        assertEquals(env.image(), result.image());
        assertEquals("linux/amd64;crystal=1.7.3", result.lock());
        assertThrows(BuildException.class, () ->
            tools.resolve(new ToolchainCatalog.Query(name, "linux/arm64", List.of())));
        assertThrows(BuildException.class, () ->
            tools.resolve(new ToolchainCatalog.Query(name,
                    "linux/amd64",
                    List.of(new ToolRequirement("crystal", "2.x", "project")))));
        BuildPipelineDto base = save("preset:" + name,
            result.lock(),
            env.image(),
            "shell");
        assertEquals(BuildPipelineDto.AUTOMATIC_TOOLS, base.schemaVersion());
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES('managed','p','https://github.com/team/repo','BRANCH','main',?,?,'QUEUED',CURRENT_TIMESTAMP,?)
            """,
            COMMIT,
            env.image(),
            base.id());
        languages.save(new Change(1, List.of()), "operator");
        BuildPipelineStageDto dispatched = mapper
            .findTaskStages("managed")
            .getFirst();
        assertEquals("preset:" + name, dispatched.autoToolchain());
        assertEquals(result.lock(), dispatched.toolchainLock());
        assertThrows(BuildException.class, () ->
            tools.resolve(new ToolchainCatalog.Query(name, "linux/amd64", List.of())));
        assertThrows(BuildException.class, () ->
            save("preset:" + name, result.lock(), env.image(), "shell"));
    }

    @Test
    void rulesConstrainBuiltinsAndRejectCommandOrPathInjection() {
        presets(go("first", "1", "1.22.0", "linux/amd64", null),
            go("second", "2", "1.23.2", "linux/amd64", null));
        Rule rule = new Rule("go", true, List.of(), "1.23.x", "second");
        languages.save(new Change(0, List.of(rule)), "operator");
        assertEquals("linux/amd64;go=1.23.2",
            tools
                .resolve(new ToolchainCatalog.Query("go", "linux/amd64", List.of()))
                .lock());
        for (Rule invalid : List.of(new Rule("go", true, List.of(List.of("../bad")), "*", "first"),
            new Rule("custom:sh:eval",
                true,
                List.of(List.of("sample")),
                "*",
                "second"),
            new Rule("go", true, List.of(), ">=2", "second"))) {
            assertThrows(BuildException.class, () ->
                languages.save(new Change(1, List.of(invalid)), "operator"));
        }
        assertEquals(1, languages.view().revision());
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("tools.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @BeforeEach
    void project() {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch,deployment_policy)
            VALUES('p','Repository','https://github.com/team/repo','BRANCH','main','main','CONTAINER_ALLOWED')
            """);
    }

    @Resource
    private RecipeGrantService grants;

    @Resource
    private SqlSession session;

    private String grantFixture(boolean organization) {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES
            ('q','New','https://github.com/team/service','BRANCH','main','main'),
            ('r','Other','https://github.com/team-next/other','BRANCH','main','main')
            """);
        BuildPipelineDto base = save("npm", LOCK);
        pipelines.publishRecipe("node", "p", base.id(), "admin");
        RecipeGrantDto.Request request = new RecipeGrantDto.Request("node",
            1,
            organization ? null : "q",
            organization);
        grants.grant("p", request, "admin");
        grants.grant("p", request, "admin");
        assertEquals(1, grants.list("p").issued().size());
        assertEquals(1, grants.list("p").versions().size());
        assertEquals(0, grants.list("r").received().size());
        return grants.list("q").received().getFirst().id();
    }

    @Test
    void reusesOnlyThePublishedVersionAndRequiresTargetIdentity() {
        String id = grantFixture(false);
        assertThrows(UpstreamException.class, () -> grants.preview("r", id));
        assertThrows(UpstreamException.class, () ->
            grants.bind("q", new Reuse(id, INFO)));
        assertThrows(UpstreamException.class, () ->
            grants.bind("q",
                new Reuse(id,
                    INFO.replace("fixture", "other").replace("geminilake",
                        "armv8"))));
        BuildPipelineDto draft = grants.bind("q",
            new Reuse(id, INFO.replace("fixture", "other")));
        assertNull(draft.approvedBy());
        assertNull(draft.id());
        assertEquals("q", draft.projectId());
        assertEquals(LOCK, draft.stages().getFirst().toolchainLock());
        BuildPipelineDto saved = pipelines.create("q", draft);
        assertNull(saved.approvedBy());
        grants.revoke("p", id);
        assertThrows(UpstreamException.class, () -> grants.preview("q", id));
        assertEquals(1, pipelines.list("q").size());
    }

    @Test
    void organizationIsAnExactOriginAndPathAndSourceChangesInvalidateIt() {
        String id = grantFixture(true);
        assertEquals("https://git.example.com/team/one",
            RecipeGrantServiceImpl.organization("https://git.example.com/team/one/repo.git"));
        assertNull(RecipeGrantServiceImpl.organization("https://git.example.com/team/../repo"));
        assertNull(RecipeGrantServiceImpl.organization("https://git.example.com/only"));
        assertThrows(UpstreamException.class, () -> grants.preview("r", id));
        assertThrows(UpstreamException.class, () -> grants.revoke("q", id));
        assertEquals("p", grants.preview("q", id).projectId());
        db.update("UPDATE upstream_projects SET repository='https://github.com/team/else' WHERE id='p'");
        session.clearCache();
        assertThrows(UpstreamException.class, () -> grants.preview("q", id));
        grants.revoke("p", id);
    }

    private BuildPipelineDto save(String template, String lock) {
        return save(template, lock, IMAGE, "npm");
    }

    private BuildPipelineDto save(String template,
        String lock,
        String image,
        String executor) {
        return save(template, lock, image, executor, "#!/bin/sh\nexit 0");
    }

    private BuildPipelineDto save(String template,
        String lock,
        String image,
        String executor,
        String service) {
        BuildPipelineStageDto step = new BuildPipelineStageDto("compile",
            image,
            ".",
            "python".equals(executor) ? "" : "build",
            "dist",
            executor,
            "app",
            List.of(),
            null,
            null,
            300,
            null,
            null,
            null,
            null,
            null,
            template,
            lock);
        String info =
            lock != null && lock.startsWith("linux/arm64;")
                ? INFO.replace("geminilake", "armv8")
                : INFO;
        BuildPipelineDto draft = new BuildPipelineDto(null,
            "p",
            executor,
            image,
            ".",
            "dist",
            info,
            service,
            null,
            null,
            null,
            null,
            null,
            "app",
            null,
            List.of(step),
            null,
            null,
            null);
        BuildPipelineDto saved = pipelines.create("p", draft);
        return pipelines.approve("p", saved.id(), "tester");
    }

    private List<ToolRequirement> analyzeCommit() {
        return analyzeCommit("npm",
            new ToolRequirement("node", "23", "package.json"));
    }

    private List<ToolRequirement> analyzeCommit(String template,
        ToolRequirement requested) {
        List<ToolRequirement> rules = List.of(requested);
        BuildLocation location = new BuildLocation(".",
            List.of(template),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            rules);
        analyzeCommit(location);
        return rules;
    }

    private void analyzeCommit(BuildLocation location) {
        UpstreamAnalysisDto report = new UpstreamAnalysisDto(COMMIT,
            List.of(),
            location.templates(),
            List.of(location),
            false,
            List.of(),
            List.of(),
            false,
            List.of(),
            false,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            false,
            0,
            List.of());
        when(analysis.preview("p", COMMIT, List.of())).thenReturn(report);
    }

    @Test
    void preservesApprovedDistBuildAndServiceUntilRuntimeRequirementsChange() {
        String service =
            "#!/bin/sh\n# sspks-node=dist/api.js\n        nohup /bin/sh -c 'exec node ./dist/api.js' >> log\n";
        BuildPipelineDto saved = save("npm", LOCK, IMAGE, "npm", service);
        String original = snapshots.write(List.of(new Step(Kind.BUILD_SPK, saved.id())));
        UpstreamAnalysisServiceImpl reader = new UpstreamAnalysisServiceImpl();
        ReflectionTestUtils.setField(reader,
            "objectMapper",
            new ObjectMapper());
        for (String fields : List.of("",
            "\"files\":[\"dist\"],",
            "\"files\":[\"dist\"],\"type\":\"module\",",
            "\"files\":[\"dist\"],\"dependencies\":{\"lib\":\"1\"},")) {
            String manifest =
                "{" +
                fields +
                "\"scripts\":{\"build\":\"tsc\",\"start\":\"node dist/api.js\"}}";
            BuildLocation location = reader
                .buildLocations(new HttpsGitVersionLookup.BuildFiles(List.of("package.json", "package-lock.json"),
                        Map.of("package.json", manifest),
                        List.of(),
                        false))
                .getFirst();
            analyzeCommit(location);
            if (fields.contains("module") || fields.contains("dependencies")) {
                assertThrows(UpstreamException.class, () ->
                    adaptation.adaptTools("p", COMMIT, original));
            } else {
                assertEquals(original,
                    adaptation.adaptTools("p", COMMIT, original));
            }
        }
        BuildPipelineStageDto step = mapper.findStages(saved.id()).getFirst();
        assertEquals("build", step.command());
        assertEquals("dist", step.artifactPath());
        assertEquals(service,
            mapper.findRevision("p", saved.id()).serviceScript());
    }

    @Test
    void changedDirectoryOrConflictingNodeManagerCannotReuseAnApprovedLock() {
        BuildPipelineDto base = save("npm", LOCK);
        String original = snapshots.write(List.of(new Step(Kind.BUILD_SPK, base.id())));
        analyzeCommit("npm",
            new ToolRequirement("node", ">=20", "package.json"));
        assertEquals(original, adaptation.adaptTools("p", COMMIT, original));
        assertLockReview(original, "ui", List.of("npm"), "0030103");
        assertLockReview(original, ".", List.of("go", "python"), "0030104");
        assertLockReview(original, ".", List.of("npm", "pnpm"), "0030105");
        assertLockReview(original, ".", List.of("pnpm"), "0030105");
        assertEquals(1,
            db.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions WHERE project_id='p'",
                Integer.class));
    }

    private void assertLockReview(String original,
        String directory,
        List<String> templates,
        String error) {
        analyzeCommit(new BuildLocation(directory,
                templates,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(new ToolRequirement("node", ">=20", "package.json"))));
        UpstreamException failure = assertThrows(UpstreamException.class, () ->
            adaptation.adaptTools("p", COMMIT, original));
        assertEquals(error, failure.getErrorCode());
    }

    @Test
    void memberEnginesRelockOnlyTheRunWithinApprovedNodePresets() {
        Environment old = node("first", "3", "20.12.0");
        Environment compatible = node("next", "4", "22.14.0");
        presets(old);
        Resolution initial = tools.resolve(new ToolchainCatalog.Query("npm", "linux/amd64", List.of()));
        BuildPipelineDto saved = save("preset:npm",
            initial.lock(),
            initial.image(),
            "npm");
        String original = snapshots.write(List.of(new Step(Kind.BUILD_APPLICATION, saved.id()),
                new Step(Kind.PACKAGE_SPK, saved.id())));
        presets(old, compatible);
        List<ToolRequirement> constraints = ToolDeclarations.inspect(new ObjectMapper(),
            ".",
            List.of("npm"),
            List.of("package.json", "package-lock.json"),
            Map.of("package.json",
                "{\"workspaces\":[\"apps/*\"]}",
                "apps/ui/package.json",
                "{\"engines\":{\"node\":\">=22\"}}",
                "docs/package.json",
                "{\"engines\":{\"node\":\"16\"}}"),
            new ArrayList<>());
        analyzeCommit(new BuildLocation(".",
                List.of("npm"),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                constraints));
        List<Step> rebound = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        String revision = rebound.getFirst().value();
        assertNotEquals(saved.id(), revision);
        assertEquals(revision, rebound.getLast().value());
        assertEquals(compatible.image(),
            mapper.findStages(revision).getFirst().image());
        assertEquals(old.image(),
            mapper.findStages(saved.id()).getFirst().image());
        assertEquals("auto:" + saved.id(),
            mapper.findRevision("p", revision).approvedBy());
    }

    private Environment node(String name, String digest, String version) {
        return new Environment(name,
            "npm",
            "sha256:" + digest.repeat(64),
            null,
            320,
            null,
            null,
            null,
            null,
            null,
            Map.of("node", version, "npm", "10.9.1"),
            "linux/amd64");
    }

    private Resolution resolve(BuildPipelineDto base,
        List<ToolRequirement> rules) {
        String platform = base
            .stages()
            .getFirst()
            .toolchainLock()
            .split(";")[0];
        String nextImage = "docker.io/library/node@sha256:" + "b".repeat(64);
        Resolution result = new Resolution("npm",
            platform,
            nextImage,
            platform + ";node=23.1.0",
            "23.1.0",
            Map.of("node", "23.1.0"),
            "REGISTRY",
            null);
        doReturn(result).when(tools).recheck(base.stages().getFirst(), rules);
        return result;
    }

    private void presets(Environment... values) {
        settings.saveAutomation(new AutomationSettings(180,
                2,
                5,
                3,
                30,
                List.of(),
                List.of(values),
                settings.automation().revision(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null),
            "tester");
    }

    private Environment go(String name,
        String digest,
        String version,
        String platform,
        String archive) {
        return new Environment(name,
            "shell",
            "sha256:" + digest.repeat(64),
            archive,
            "1".equals(digest) ? 320 : 240,
            null,
            null,
            null,
            null,
            null,
            Map.of("go", version, "unrelated", "1"),
            platform);
    }

    @Test
    void rechecksAutomaticPresetAndOnlyDispatchesImmutableStageToWorker() {
        Environment first = go("previous", "1", "1.22.2", "linux/amd64", null);
        Environment second = go("current", "2", "1.23.3", "linux/amd64", null);
        presets(first);
        Resolution selected = tools.resolve(new ToolchainCatalog.Query("go", "linux/amd64", List.of()));
        assertEquals("linux/amd64;go=1.22.2", selected.lock());
        BuildPipelineDto base = save("preset:go",
            selected.lock(),
            selected.image(),
            "shell");
        String original = snapshots.write(List.of(new Step(Kind.BUILD_APPLICATION, base.id()),
                new Step(Kind.PACKAGE_SPK, base.id())));
        presets(first, second);
        analyzeCommit("go", new ToolRequirement("go", ">=1.22", "go.mod"));
        assertEquals(original, adaptation.adaptTools("p", COMMIT, original));
        analyzeCommit("go", new ToolRequirement("go", ">=1.23", "go.mod"));
        List<Step> next = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        String id = next.getFirst().value();
        assertNotEquals(base.id(), id);
        assertEquals(id, next.getLast().value());
        assertEquals("auto:" + base.id(),
            mapper.findRevision("p", id).approvedBy());
        assertEquals(selected.lock(),
            mapper.findStages(base.id()).getFirst().toolchainLock());
        assertEquals("linux/amd64;go=1.23.3",
            mapper.findStages(id).getFirst().toolchainLock());
        assertEquals(BuildPipelineDto.LIMITED_STEPS,
            mapper.findRevision("p", id).schemaVersion());
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES('task','p','https://github.com/team/repo','BRANCH','main',?,?,'QUEUED',CURRENT_TIMESTAMP,?)
            """,
            COMMIT,
            second.image(),
            id);
        BuildPipelineStageDto dispatched = mapper
            .findTaskStages("task")
            .getFirst();
        assertEquals(second.image(), dispatched.image());
        assertEquals(240, dispatched.timeoutSeconds());
        assertNull(dispatched.autoToolchain());
        assertNull(dispatched.toolchainLock());
    }

    @Test
    void rejectsForgedPresetAndStopsOnAmbiguousIncompatibleOrArchivedReplacements() {
        Environment first = go("initial", "1", "1.22.2", "linux/amd64", null);
        presets(first);
        String lock = "linux/amd64;go=1.22.2";
        assertThrows(BuildException.class, () ->
            save("preset:go", lock, IMAGE, "shell"));
        assertThrows(BuildException.class, () ->
            save("preset:go",
                lock.replace("1.22", "1.23"),
                first.image(),
                "shell"));
        BuildPipelineStageDto stage = save("preset:go",
            lock,
            first.image(),
            "shell")
            .stages()
            .getFirst();
        List<ToolRequirement> need = List.of(new ToolRequirement("go", ">=1.23", "go.mod"));
        presets(go("arm", "2", "1.23.0", "linux/arm64", null),
            go("offline", "3", "1.23.0", "linux/amd64", "4".repeat(64)));
        assertEquals(BuildErrorCode.TOOLCHAIN_PRESET_MISSING.getCode(),
            assertThrows(BuildException.class, () ->
                tools.recheck(stage, need)).getErrorCode());
        presets(go("one", "2", "1.23.0", "linux/amd64", null),
            go("two", "3", "1.24.0", "linux/amd64", null));
        assertEquals(BuildErrorCode.TOOLCHAIN_AMBIGUOUS.getCode(),
            assertThrows(BuildException.class, () ->
                tools.recheck(stage, need)).getErrorCode());
        assertEquals(BuildErrorCode.TOOLCHAIN_CONFLICT.getCode(),
            assertThrows(BuildException.class, () ->
                tools.recheck(stage,
                    List.of(need.getFirst(),
                        new ToolRequirement("go", "<1.23", "toolchain")))).getErrorCode());
    }

    @Test
    void updatesOnlyTheRunAndKeepsBothApprovalRecords() {
        BuildPipelineDto base = save("npm", LOCK);
        assertEquals(17, base.schemaVersion());
        assertEquals(LOCK, mapper.recentToolchains().getFirst().lock());
        Resolution expected = resolve(base, analyzeCommit());
        String original = snapshots.write(List.of(new Step(Kind.BUILD_APPLICATION, base.id()),
                new Step(Kind.PACKAGE_SPK, base.id())));
        List<Step> next = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        String id = next.getFirst().value();
        assertNotEquals(base.id(), id);
        assertEquals(id, next.getLast().value());
        assertEquals("auto:" + base.id(),
            mapper.findRevision("p", id).approvedBy());
        assertEquals("tester",
            mapper.findRevision("p", base.id()).approvedBy());
        assertEquals(LOCK,
            mapper.findStages(base.id()).getFirst().toolchainLock());
        assertEquals(expected.lock(),
            mapper.findStages(id).getFirst().toolchainLock());
        assertEquals(expected.image(), mapper.findRevision("p", id).image());
        assertEquals(300, mapper.findStages(id).getFirst().timeoutSeconds());
    }

    @ParameterizedTest
    @CsvSource({
        "dotnet,mcr.microsoft.com/dotnet/sdk,dotnet=8.0.413,dotnet=9.0.201,dotnet,9.0,global.json",
        "composer,docker.io/library/php,php=8.3.1;composer=2.10.1,php=8.4.0;composer=2.11.1,php,8.4,composer.json",
        "cmake,docker.io/library/gcc,gcc=13.5.0;cmake=3.30.0,gcc=15.2.0;cmake=4.1.2,cmake,4.1,CMakeLists.txt",
    })
    void propagatesNewLocksToBuildAndPackageAndPreservesApprovedRevision(String template,
        String repo,
        String initial,
        String replacement,
        String tool,
        String constraint,
        String evidence) {
        String first = "linux/amd64;" + initial;
        String second = "linux/amd64;" + replacement;
        if (!template.equals("dotnet")) {
            first += ";sha256=" + "c".repeat(64);
            second += ";sha256=" + "d".repeat(64);
        }
        BuildPipelineDto base = save(template,
            first,
            repo + "@sha256:" + "1".repeat(64),
            "shell");
        List<ToolRequirement> rules = analyzeCommit(template,
            new ToolRequirement(tool, constraint, evidence));
        String image = repo + "@sha256:" + "2".repeat(64);
        Resolution expected = new Resolution(template,
            "linux/amd64",
            image,
            second,
            "",
            Map.of(tool, constraint),
            "REGISTRY",
            null);
        doReturn(expected).when(tools).recheck(base.stages().getFirst(), rules);
        String original = snapshots.write(List.of(new Step(Kind.BUILD_APPLICATION, base.id()),
                new Step(Kind.PACKAGE_SPK, base.id())));
        List<Step> next = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        String id = next.getFirst().value();
        assertNotEquals(base.id(), id);
        assertEquals(id, next.getLast().value());
        assertEquals(first,
            mapper.findStages(base.id()).getFirst().toolchainLock());
        assertEquals(second, mapper.findStages(id).getFirst().toolchainLock());
        assertEquals(image, mapper.findRevision("p", id).image());
        assertEquals("shell", mapper.findStages(id).getFirst().executor());
    }

    private Step recipe(Kind kind,
        String id,
        List<Variant> variants,
        String fallback) {
        Settings settings = new Settings(null,
            null,
            null,
            null,
            null,
            variants,
            null,
            null,
            null,
            fallback);
        return new Step(kind,
            id,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            settings);
    }

    private Step loop(String project, List<Step> children) {
        FlowCall call = new FlowCall(project,
            "original",
            null,
            JsonNodeFactory.instance.arrayNode().add("geminilake").add("armv8"),
            null,
            2,
            null,
            false,
            children);
        return new Step(Kind.FOR_EACH,
            "SPK_MATRIX",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            call,
            null);
    }

    @Test
    void relocksFallbackEvenWhenPrimaryIsManual() {
        BuildPipelineDto primary = save(null, null);
        BuildPipelineDto fallback = save("npm", LOCK);
        Resolution expected = resolve(fallback, analyzeCommit());
        Step build = recipe(Kind.BUILD_APPLICATION,
            primary.id(),
            null,
            fallback.id());
        String original = snapshots.write(List.of(build, new Step(Kind.PACKAGE_SPK, primary.id())));
        List<Step> result = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        String id = result.getFirst().settings().fallbackRevision();
        assertNotEquals(fallback.id(), id);
        assertEquals(expected.lock(),
            mapper.findStages(id).getFirst().toolchainLock());
        assertEquals(primary.id(), result.getFirst().value());
        assertEquals(primary.id(), result.getLast().value());
        assertEquals(LOCK,
            mapper.findStages(fallback.id()).getFirst().toolchainLock());
    }

    @Test
    void inlineVariantsShareOneAnalysisAndRebindBothStepsWithoutChangingExternalCalls() {
        BuildPipelineDto intel = save("npm", LOCK);
        BuildPipelineDto arm = save("npm", LOCK.replace("amd64", "arm64"));
        List<ToolRequirement> rules = analyzeCommit();
        Resolution intelLock = resolve(intel, rules);
        Resolution armLock = resolve(arm, rules);
        List<Variant> variants = List.of(new Variant("geminilake", intel.id()),
            new Variant("armv8", arm.id()));
        List<Step> children = List.of(recipe(Kind.BUILD_APPLICATION, "", variants, null),
            recipe(Kind.PACKAGE_SPK, "", variants, null),
            new Step(Kind.VERIFY_SPK, "7.0-40000"));
        Step external = loop("other", children);
        String original = snapshots.write(List.of(loop(null, children), external));
        List<Step> result = snapshots.readSteps(adaptation.adaptTools("p", COMMIT, original));
        FlowCall call = result.getFirst().call();
        assertEquals(snapshots.runId("p", snapshots.write(call.steps())),
            call.revision());
        assertEquals(external.call().argument(), call.argument());
        assertEquals(2, call.concurrency());
        List<Variant> next = call.steps().getFirst().settings().variants();
        assertEquals(next, call.steps().get(1).settings().variants());
        assertEquals("geminilake", next.getFirst().architecture());
        assertEquals("armv8", next.getLast().architecture());
        assertEquals(intelLock.lock(),
            mapper
                .findStages(next.getFirst().revision())
                .getFirst()
                .toolchainLock());
        assertEquals(armLock.lock(),
            mapper
                .findStages(next.getLast().revision())
                .getFirst()
                .toolchainLock());
        assertEquals(snapshots.readSteps(original).getLast(), result.getLast());
        verify(analysis).preview("p", COMMIT, List.of());
        verify(tools).recheck(intel.stages().getFirst(), rules);
        verify(tools).recheck(arm.stages().getFirst(), rules);
    }

    @Test
    void manualVariantsAndExternalCallsDoNotFetchGit() {
        BuildPipelineDto manual = save(null, null);
        BuildPipelineDto external = save("npm", LOCK);
        List<Variant> variants = List.of(new Variant("geminilake", manual.id()));
        String original = snapshots.write(List.of(loop(null,
                    List.of(recipe(Kind.BUILD_APPLICATION,
                            external.id(),
                            variants,
                            null))),
                loop("other",
                    List.of(new Step(Kind.BUILD_APPLICATION, external.id())))));
        assertEquals(original, adaptation.adaptTools("p", COMMIT, original));
        verifyNoInteractions(analysis, tools);
    }

    @Test
    void ignoresManualImagesAndRejectsPartialPins() {
        BuildPipelineDto manual = save(null, null);
        String original = snapshots.write(List.of(new Step(Kind.BUILD_SPK, manual.id())));
        assertEquals(original, adaptation.adaptTools("p", COMMIT, original));
        verifyNoInteractions(analysis, tools);
        assertThrows(BuildException.class, () -> save(null, LOCK));
        assertThrows(BuildException.class, () ->
            save("npm", "linux/amd64;python=3.12"));
    }
}
