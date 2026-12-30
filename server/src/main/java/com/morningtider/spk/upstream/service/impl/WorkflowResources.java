package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.build.service.BuildLockedDependencyService;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.upstream.component.UpstreamSourceValue;
import com.morningtider.spk.upstream.component.UpstreamWorkflowPorts;
import com.morningtider.spk.upstream.component.UpstreamWorkflowSpkSources;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Dependency;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ResourcePreview;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.ResourceReleaseCache.Cached;
import com.morningtider.spk.upstream.service.impl.ResourceReleaseCache.Key;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 资源获取、校验与依赖归档交接。事务边界由编排服务统一管理。
 */
@Component
class WorkflowResources {

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private ForgeReleases forges;

    @Resource
    private BuildDependencyArchiveService dependencyArchives;

    @Resource
    private BuildLockedDependencyService lockedDependencies;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private GitCredentialService credentials;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private ResourceReleaseCache releaseCache;

    @Resource
    private UpstreamWorkflowSpkSources spkSources;

    @Resource
    private PackageStore packages;

    @Resource
    private ObjectMapper mapper;

    @Value("${platform.storage}")
    private String storage;

    @Resource
    private UpstreamResourceService reusableResources;

    @Resource
    private WorkflowBuilds flowBuilding;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    ResourcePreview previewResource(String projectId, Step step) {
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        if (step == null || step.kind() != Kind.RESOURCE || step.value() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        if (step.settings() != null && step.settings().resource() != null) {
            Step previous = flowSnapshots.savedStep(projectId, step.id());
            step = reusableResources.resolveFollowing(reusableResources.pin(step, previous));
        }
        try {
            Map<String, JsonNode> inputs =
                step.values() == null
                    ? Map.of()
                    : step
                          .values()
                          .inputs()
                          .stream()
                          .filter(input ->
                                  input.binding() == null &&
                                  input.literal() != null)
                          .collect(Collectors.toMap(ValueInput::name,
                                  ValueInput::literal));
            return switch (step.value()) {
                case "GIT" -> {
                    UpstreamCandidateDto source = projects.preview(project);
                    yield new ResourcePreview(source.ref(),
                        source.commitSha(),
                        null,
                        null,
                        project.repository());
                }
                case "PROJECT_RELEASE", "RELEASE", "WEBSITE_RELEASE" -> {
                    UpstreamCandidateDto release = "PROJECT_RELEASE".equals(step.value())
                        ? projects.preview(project)
                        : releaseByTag(project,
                              previewInput(inputs, "repository"),
                              previewInput(inputs, "tag"));
                    UpstreamAssetDto asset = selectResourceAsset(step,
                        release,
                        inputs);
                    yield new ResourcePreview(release.ref(),
                        release.commitSha(),
                        asset.name(),
                        asset.digest().substring(7),
                        asset.downloadUrl());
                }
                case "WEBSITE", "DIRECT", "ARCHIVE", "BINARY" -> {
                    String address = previewInput(inputs, "url");
                    if ("WEBSITE".equals(step.value())) address =
                        spkSources.discover(address,
                            previewInput(inputs, "suffix"));
                    yield new ResourcePreview(null,
                        null,
                        "BINARY".equals(step.value())
                            ? previewInput(inputs, "name")
                            : fileName(address),
                        previewInput(inputs, "sha256"),
                        address);
                }
                case "UPLOAD" -> {
                    SpkArtifactDto packageInfo = packages.find(previewInput(inputs, "artifactId"),
                        false);
                    yield new ResourcePreview(packageInfo.getVersion(),
                        null,
                        packageInfo.getPackageId(),
                        packageInfo.getSha256(),
                        null);
                }
                case "SOURCE_ARCHIVE" -> new ResourcePreview(null,
                    previewInput(inputs, "commit"),
                    null,
                    null,
                    previewInput(inputs, "repository"));
                case "STORED_ARCHIVE" -> new ResourcePreview(null,
                    null,
                    null,
                    dependencyArchives
                        .describe(previewInput(inputs, "sha256"))
                        .sha256(),
                    null);
                case "CATALOG" -> {
                    ExternalPackageDto entry = spkSources.previewCatalog(previewInput(inputs, "sourceId"),
                        previewInput(inputs, "sourceUrl"),
                        previewInput(inputs, "packageId"),
                        resourceTarget(inputs));
                    yield new ResourcePreview(entry.version(),
                        null,
                        fileName(entry.downloadUrl()),
                        null,
                        entry.downloadUrl());
                }
                default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
            };
        } catch (IOException | IllegalArgumentException failure) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
    }

    private String previewInput(Map<String, JsonNode> inputs, String name) {
        JsonNode value = inputs.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        return value.asText();
    }

    private String fileName(String address) {
        String path = URI.create(address).getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    Slot acquireResource(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        String mode = step.value();
        if ("LOCAL_APPLICATION".equals(mode)) {
            Map<String, JsonNode> parameters = flowSnapshots
                .source(run)
                .parameters();
            JsonNode archive =
                parameters == null ? null : parameters.get("localApplication");
            JsonNode version =
                parameters == null
                    ? null
                    : parameters.get("localPackageVersion");
            if (!ValueType.ARCHIVE.accepts(archive) ||
                !ValueType.STRING.accepts(version)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
            }
            return slot.invocation("SUCCEEDED",
                "已固定本次上传的应用归档。",
                List.of(),
                Map.of("archive", archive, "version", version));
        }
        Map<String, JsonNode> inputs = flowBuilding
            .resolveValues(step, nodes, null)
            .inputs();
        if ("BINARY".equals(mode)) {
            BuildDependencyArchiveDto result = dependencyArchives.fetchBinary(inputs.get("url").asText(),
                inputs.get("sha256").asText(),
                inputs.get("name").asText());
            return slot.invocation("SUCCEEDED",
                "已核对原文件摘要并生成构建归档。",
                List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        if ("STORED_ARCHIVE".equals(mode)) {
            BuildDependencyArchiveDto result = dependencyArchives.describe(inputs.get("sha256").asText());
            return slot.invocation("SUCCEEDED",
                "已定位平台归档。",
                List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        if ("ARCHIVE".equals(mode) || "SOURCE_ARCHIVE".equals(mode)) {
            Kind type = "ARCHIVE".equals(mode)
                ? Kind.FETCH_ARCHIVE
                : Kind.PREPARE_SOURCE;
            BuildDependencyArchiveDto result = archiveFor(run, type, inputs);
            return slot.invocation("SUCCEEDED",
                "已固定资源归档。",
                List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        SpkArtifactDto artifact = switch (mode) {
            case "UPLOAD" -> {
                String id = inputs.get("artifactId").asText();
                packages.verifyFile(id);
                yield packages.find(id, false);
            }
            case "DIRECT" -> spkSources.fetch(run.getId(),
                inputs.get("url").asText(),
                inputs.get("sha256").asText());
            case "WEBSITE" -> spkSources.fetch(run.getId(),
                spkSources.discover(inputs.get("url").asText(),
                    inputs.get("suffix").asText()),
                inputs.get("sha256").asText());
            case "CATALOG" -> catalogArtifact(run, step, inputs);
            case
                "PROJECT_RELEASE",
                "RELEASE",
                "WEBSITE_RELEASE" -> releaseArtifact(run, step, inputs);
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        };
        return spkOutput(artifact, slot);
    }

    private UpstreamCandidateDto releaseByTag(UpstreamProjectDto project,
        String repository,
        String tag) {
        if (!repository.startsWith("https://github.com/")) {
            if (repository.equals(project.repository()) &&
                project.credentialId() != null) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            return forges.byTag(repository, tag);
        }
        if (project.githubCredentialId() != null &&
            repository.equals(project.repository())) {
            return versions.releaseByTag(repository,
                tag,
                project.githubCredentialId());
        }
        return versions.releaseByTag(repository, tag);
    }

    SpkArtifactDto releaseArtifact(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, JsonNode> inputs) throws Exception {
        // 动态资源的固定选择和跟随选择在入队时均已绑定修订。旧运行不会重新解析最新标签。
        Key key = null;
        if ("RELEASE".equals(step.value()) &&
            step.settings() != null &&
            step.settings().resource() != null &&
            step.settings().resource().followLatest() != null) {
            key = new Key(previewInput(inputs, "repository"),
                previewInput(inputs, "tag"),
                previewInput(inputs, "suffix"),
                step.settings().resource().sha256());
            Cached cached = releaseCache.read(key);
            if (cached != null) {
                return imports.storeDetectedAsset(run.getProjectId(),
                    run.getId(),
                    cached.release(),
                    cached.asset(),
                    cached.file());
            }
        }
        UpstreamCandidateDto release = "PROJECT_RELEASE".equals(step.value())
            ? flowSnapshots.candidate(run)
            : releaseByTag(flowSnapshots.project(run.getProjectId()),
                  inputs.get("repository").asText(),
                  inputs.get("tag").asText());
        UpstreamAssetDto asset = selectResourceAsset(step, release, inputs);
        Path file = Files.createTempFile("workflow-release-", ".spk");
        try {
            imports.download(asset, file);
            if (!imports.matchesAsset(asset, file)) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
            // 升级前没有副本的历史快照仅按原标签和原摘要回填。
            if (key != null) releaseCache.save(key, release, asset, file);
            return imports.storeDetectedAsset(run.getProjectId(),
                run.getId(),
                release,
                asset,
                file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private UpstreamAssetDto selectResourceAsset(Step step,
        UpstreamCandidateDto release,
        Map<String, JsonNode> inputs) throws IOException {
        String suffix = previewInput(inputs, "suffix");
        if ("WEBSITE_RELEASE".equals(step.value())) {
            suffix = fileName(spkSources.discover(previewInput(inputs, "url"),
                    suffix,
                    flowBuilding.versionFromTag(release.ref())));
        }
        UpstreamAssetDto asset = selectAsset(release, suffix);
        if ("WEBSITE_RELEASE".equals(step.value()) &&
            !asset.name().equals(suffix)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_LINK_SELECTION);
        }
        if (step.settings() != null &&
            step.settings().resource() != null &&
            !("sha256:" + step.settings().resource().sha256()).equalsIgnoreCase(asset.digest())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return asset;
    }

    private ExternalCatalogTargetDto resourceTarget(Map<String, JsonNode> inputs) {
        return new ExternalCatalogTargetDto(previewInput(inputs, "unique"),
            previewInput(inputs, "arch"),
            previewInput(inputs, "firmware"));
    }

    private SpkArtifactDto catalogArtifact(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, JsonNode> inputs) throws Exception {
        return spkSources.fromCatalog(run.getId(),
            inputs.get("sourceId").asText(),
            inputs.get("sourceUrl").asText(),
            inputs.get("packageId").asText(),
            resourceTarget(inputs),
            step.settings() != null &&
                Boolean.TRUE.equals(step.settings().useCatalogDownloadToken()));
    }

    Slot acquireSpk(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        SpkArtifactDto artifact;
        if (step.kind() == Kind.USE_SPK) {
            packages.verifyFile(step.value());
            artifact = packages.find(step.value(), false);
        } else {
            Map<String, JsonNode> inputs = flowBuilding
                .resolveValues(step, nodes, null)
                .inputs();
            if (step.kind() == Kind.FETCH_SPK) {
                artifact = spkSources.fetch(run.getId(),
                    inputs.get("url").asText(),
                    inputs.get("sha256").asText());
            } else {
                artifact = catalogArtifact(run, step, inputs);
            }
        }
        return spkOutput(artifact, slot);
    }

    private Slot spkOutput(SpkArtifactDto artifact, Slot slot) {
        Slot result = slot.result("SUCCEEDED",
            artifact.getId(),
            null,
            "已取得 SPK 版本。");
        return new Slot(result.state(),
            result.artifactId(),
            null,
            result.message(),
            result.attempts(),
            result.readyAt(),
            result.completedAt(),
            result.log(),
            null,
            Map.of("artifactId",
                TextNode.valueOf(artifact.getId()),
                "packageId",
                TextNode.valueOf(artifact.getPackageId()),
                "version",
                TextNode.valueOf(artifact.getVersion()),
                "sha256",
                TextNode.valueOf(artifact.getSha256())),
            null);
    }

    record ReleaseReference(String repository,
        UpstreamCandidateDto candidate) {}

    Map<String, JsonNode> detectionOutputs(SourceSnapshot source) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        UpstreamCandidateDto candidate = source.candidate();
        if (source.repository() != null) result.put("repository",
            TextNode.valueOf(source.repository()));
        if (candidate.ref() != null) result.put("ref",
            TextNode.valueOf(candidate.ref()));
        if (candidate.commitSha() != null) result.put("commit",
            TextNode.valueOf(candidate.commitSha()));
        if ("RELEASE".equals(candidate.source()) && source.repository() != null) {
            result.put("release",
                mapper.valueToTree(new ReleaseReference(source.repository(), candidate)));
        }
        return result;
    }

    Slot executeArchiveNode(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = flowBuilding
            .resolveValues(step, nodes, null)
            .inputs();
        if (step.kind() == Kind.RESOLVE_RELEASE) {
            String repository = inputs.get("repository").asText();
            UpstreamCandidateDto candidate = releaseByTag(flowSnapshots.project(run.getProjectId()),
                repository,
                inputs.get("tag").asText());
            return slot.invocation("SUCCEEDED",
                "已固定发行版和附件清单。",
                List.of(),
                Map.of("release",
                    mapper.valueToTree(new ReleaseReference(repository, candidate))));
        }
        BuildDependencyArchiveDto archive = archiveFor(run,
            step.kind(),
            inputs);
        return slot.invocation("SUCCEEDED",
            step.kind() == Kind.PREPARE_SOURCE
                ? "已准备固定提交的源码归档，构建时核对 Git 树。"
                : "已校验依赖归档。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
    }

    private BuildDependencyArchiveDto archiveFor(UpstreamWorkflowRunDo run,
        Kind kind,
        Map<String, JsonNode> inputs) {
        return switch (kind) {
            case RELEASE_ARCHIVE -> {
                ReleaseReference source = mapper.convertValue(inputs.get("release"),
                    ReleaseReference.class);
                yield imports.prepareSnapshotAsset(source.candidate(),
                    inputs.get("name").asText());
            }
            case PREPARE_SOURCE -> {
                if (flowSnapshots.source(run).credentialId() != null) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                }
                yield imports.prepareSourceArchive(inputs.get("repository").asText(),
                    inputs.get("commit").asText());
            }
            case FETCH_ARCHIVE -> dependencyArchives.fetch(inputs.get("url").asText(),
                inputs.get("sha256").asText());
            case PREPARE_NPM -> lockedDependencies.npm(sourceFile(run, inputs));
            case PREPARE_UV -> {
                String mode = inputs.get("sourceMode").asText();
                if (!List.of("wheels", "fallback").contains(mode)) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
                }
                yield lockedDependencies.uv(sourceFile(run, inputs),
                    inputs.get("platform").asText(),
                    inputs.get("python").asText(),
                    "fallback".equals(mode));
            }
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        };
    }

    Slot prepareEnvironment(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = flowBuilding
            .resolveValues(step, nodes, null)
            .inputs();
        Map<String, JsonNode> archives = new LinkedHashMap<>();
        for (Dependency item : step.settings().dependencies()) {
            Kind type = UpstreamWorkflowPorts.dependencyExecutor(item.kind());
            Map<String, JsonNode> row = new LinkedHashMap<>();
            UpstreamWorkflowPorts.contract(type)
                .inputs()
                .forEach(port ->
                    row.put(port.name(),
                        inputs.get(item.name() + "-" + port.name())));
            archives.put(item.name(),
                mapper.valueToTree(archiveFor(run, type, row)));
        }
        return slot.invocation("SUCCEEDED",
            "已准备 " + archives.size() + " 项环境依赖。",
            List.of(),
            archives);
    }

    Slot readSourceValue(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = flowBuilding
            .resolveValues(step, nodes, null)
            .inputs();
        String value = UpstreamSourceValue.extract(mapper,
            sourceFile(run, inputs),
            inputs.get("format").asText(),
            inputs.get("selector").asText());
        return slot.invocation("SUCCEEDED",
            "已从固定提交读取字段。",
            List.of(),
            Map.of("text", TextNode.valueOf(value)));
    }

    private byte[] sourceFile(UpstreamWorkflowRunDo run,
        Map<String, JsonNode> inputs) {
        String repository = inputs.get("repository").asText();
        SourceSnapshot source = flowSnapshots.source(run);
        GitRepositoryAccessDto access =
            source.credentialId() != null &&
            repository.equals(source.repository())
                ? credentials.resolve(source.credentialId(), repository)
                : null;
        return git.sourceFile(repository,
            inputs.get("commit").asText(),
            inputs.get("path").asText(),
            access);
    }

    Slot prepareLockedDependencies(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = flowBuilding
            .resolveValues(step, nodes, null)
            .inputs();
        BuildDependencyArchiveDto archive = archiveFor(run,
            step.kind(),
            inputs);
        return slot.invocation("SUCCEEDED",
            "已按锁文件准备离线依赖。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
    }

    /**
     * 保留同一次文件校验得到的摘要，避免在执行升级验收时重新查询或信任流程输入。
     */
    record VerifiedPackage(Path file, String sha256) {}

    VerifiedPackage packageFile(UpstreamWorkflowRunDo run,
        Step input,
        String artifactId) throws IOException {
        if (artifactId != null) {
            SpkFileVerification verified = packages.verifyFile(artifactId);
            return new VerifiedPackage(verified.file(), verified.sha256());
        }
        UpstreamAssetDto asset = selectAsset(flowSnapshots.candidate(run),
            input.value());
        return new VerifiedPackage(verifyDownload(run, input.id(), asset),
            asset.digest().substring("sha256:".length()));
    }

    Path stagedFile(UpstreamWorkflowRunDo run, String sourceId) {
        Path staging = Path.of(storage).resolve("workflow-staging");
        Path legacy = staging.resolve(run.getId() + ".spk");
        return Files.exists(legacy)
            ? legacy
            : staging.resolve(run.getId() + "-" + sourceId + ".spk");
    }

    void download(UpstreamWorkflowRunDo run,
        String sourceId,
        UpstreamAssetDto asset) throws IOException {
        Path staged = stagedFile(run, sourceId);
        Files.createDirectories(staged.getParent());
        if (Files.getFileStore(staged.getParent()).getUsableSpace() / 3 <
            asset.size()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
        }
        Path partial = Files.createTempFile(staged.getParent(),
            run.getId(),
            ".part");
        try {
            imports.download(asset, partial);
            Files.move(partial,
                staged,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    Path verifyDownload(UpstreamWorkflowRunDo run,
        String sourceId,
        UpstreamAssetDto asset) throws IOException {
        Path staged = stagedFile(run, sourceId);
        if (!Files.exists(staged) || !imports.matchesAsset(asset, staged)) {
            Files.deleteIfExists(staged);
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return staged;
    }

    UpstreamAssetDto selectAsset(UpstreamCandidateDto candidate,
        String suffix) {
        return ReleaseSpkSelector.select(candidate, suffix);
    }
}
