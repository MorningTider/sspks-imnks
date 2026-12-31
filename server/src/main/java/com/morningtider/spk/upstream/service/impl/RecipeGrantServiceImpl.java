package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildRecipeVersionDto;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.upstream.dto.RecipeGrantDto;
import com.morningtider.spk.upstream.dto.RecipeGrantDto.Grant;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto.Reuse;
import com.morningtider.spk.upstream.entity.RecipeGrantDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.RecipeGrantMapper;
import com.morningtider.spk.upstream.service.RecipeGrantService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 授权按不可变版本、项目和精确仓库地址生效，组织授权只匹配相同来源和相同上级路径。
 */
@Service
public class RecipeGrantServiceImpl implements RecipeGrantService {

    private static final Pattern ORGANIZATION = Pattern.compile("(https://[a-zA-Z0-9.-]+(?::[0-9]{1,5})?(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)+)/[a-zA-Z0-9_][a-zA-Z0-9_.-]*/?");

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private BuildPipelineMapper revisions;

    @Resource
    private RecipeGrantMapper grants;

    static String organization(String repository) {
        if (repository == null) return null;
        Matcher match = ORGANIZATION.matcher(repository);
        return match.matches() ? match.group(1) : null;
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.RECIPE_GRANT_INVALID);
    }

    @Override
    public RecipeGrantDto list(String project) {
        String owner = organization(projects.read(project).repository());
        List<Grant> visible = grants
            .list(project, owner)
            .stream()
            .map(g ->
                new Grant(g.id(),
                    g.recipeKey(),
                    g.version(),
                    g.sourceId(),
                    g.sourceRepository(),
                    g.targetId(),
                    g.targetRepository(),
                    g.actor(),
                    g.grantedAt()))
            .toList();
        return new RecipeGrantDto(revisions
                .findRecipeVersions(null, project, null)
                .stream()
                .map(BuildRecipeVersionDto::from)
                .toList(),
            visible
                .stream()
                .filter(g -> project.equals(g.sourceId()))
                .toList(),
            visible
                .stream()
                .filter(g -> !project.equals(g.sourceId()))
                .toList());
    }

    private BuildPipelineDto template(String project, String key, int version) {
        if (key == null || version < 1) throw invalid();
        BuildPipelineDto source = pipelines.recipeConfiguration(key, version);
        if (!project.equals(source.projectId()) ||
            source.approvedBy() == null ||
            source.packageStep() == null ||
            source.stages().isEmpty() ||
            source.serviceScript() == null ||
            source.serviceScript().isBlank() ||
            source.packageInfo() == null ||
            source.packageInfo().isBlank() ||
            "application".equals(source.template()) ||
            "package".equals(source.template())) throw invalid();
        return source;
    }

    @Override
    @Transactional
    public void grant(String project,
        RecipeGrantDto.Request request,
        String actor) {
        if (request.organization() != (request.targetId() == null) ||
            project.equals(request.targetId())) throw invalid();
        template(project, request.recipeKey(), request.version());
        String source = projects.read(project).repository();
        String destination = request.organization()
            ? organization(source)
            : projects.read(request.targetId()).repository();
        if (source == null ||
            !source.startsWith("https://") ||
            destination == null ||
            !destination.startsWith("https://")) throw invalid();
        grants.add(new RecipeGrantDo(UUID.randomUUID().toString(),
                request.recipeKey(),
                request.version(),
                project,
                source,
                request.targetId(),
                destination,
                actor,
                System.currentTimeMillis()));
    }

    @Override
    @Transactional
    public void revoke(String project, String id) {
        if (grants.revoke(project, id) != 1) throw invalid();
    }

    @Override
    public BuildPipelineDto preview(String project, String id) {
        RecipeGrantDo grant = grants.read(id);
        if (grant == null || grant.sourceId().equals(project)) throw invalid();
        UpstreamProjectDto target = projects.read(project);
        if (grant.targetId() == null) {
            if (!grant
                    .targetRepository()
                    .equals(organization(target.repository()))) throw invalid();
        } else if (!project.equals(grant.targetId()) ||
            !grant.targetRepository().equals(target.repository())) throw invalid();
        return template(grant.sourceId(), grant.recipeKey(), grant.version());
    }

    @Override
    public BuildPipelineDto bind(String project, Reuse reuse) {
        BuildPipelineDto source = preview(project, reuse.grantId());
        if (reuse.packageInfo() == null || reuse.packageInfo().isBlank()) throw invalid();
        Map<String, String> original = BuildPackageInfo.inspect(source.packageInfo());
        Map<String, String> next = BuildPackageInfo.inspect(reuse.packageInfo());
        if (next.get("package") == null ||
            next.get("package").equalsIgnoreCase(original.get("package")) ||
            !Objects.equals(next.get("arch"), original.get("arch")) ||
            !Objects.equals(next.get("install_dep_packages"),
                original.get("install_dep_packages"))) throw invalid();
        return new BuildPipelineDto(null,
            project,
            source.template(),
            source.image(),
            source.workDirectory(),
            source.artifactPath(),
            reuse.packageInfo(),
            source.serviceScript(),
            null,
            source.preUpgrade(),
            source.postUpgrade(),
            source.cleanupAfterUpgrade(),
            source.upgradePolicy(),
            source.packageStep(),
            source.schemaVersion(),
            source.stages(),
            null,
            null,
            null);
    }
}
