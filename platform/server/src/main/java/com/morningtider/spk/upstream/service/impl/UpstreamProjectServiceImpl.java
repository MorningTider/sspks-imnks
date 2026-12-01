package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 持久化可复用的仓库配置。
 */
@Service
public class UpstreamProjectServiceImpl implements UpstreamProjectService {

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private UpstreamVersionService versions;

    @Override
    public List<UpstreamProjectDto> list() {
        return projects
            .selectList(
                Wrappers.<UpstreamProjectDo>lambdaQuery().orderByAsc(
                    UpstreamProjectDo::getName,
                    UpstreamProjectDo::getId
                )
            )
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    public UpstreamProjectDto save(String id, UpstreamProjectDto draft) {
        String name = clean(draft.name());
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String branch = clean(draft.fallbackBranch());
        if (name.isEmpty() || name.length() > 120) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_PROJECT_NAME);
        }
        versions.validate(repository, source, ref, branch);
        UpstreamProjectDo project = new UpstreamProjectDo();
        project.setId(id == null ? UUID.randomUUID().toString() : id);
        project.setName(name);
        project.setRepository(repository);
        project.setSource(source);
        project.setRefName("RELEASE".equals(source) ? "" : ref);
        project.setFallbackBranch("FALLBACK".equals(source) ? branch : "");
        if (id == null) {
            projects.insert(project);
        } else if (projects.updateById(project) != 1) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_PROJECT_NOT_FOUND
            );
        }
        return toDto(project);
    }

    /**
     * 按持久化的版本来源检查候选提交。
     */
    @Override
    public UpstreamCandidateDto check(String id) {
        UpstreamProjectDo project = projects.selectById(id);
        if (project == null) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_PROJECT_NOT_FOUND
            );
        }
        return versions.preview(
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch()
        );
    }

    private String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private UpstreamProjectDto toDto(UpstreamProjectDo project) {
        return new UpstreamProjectDto(
            project.getId(),
            project.getName(),
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch()
        );
    }
}
