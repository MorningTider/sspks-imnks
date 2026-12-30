package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Type;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ResourcePin;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScriptValues;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.entity.UpstreamResourceDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamResourceMapper;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import jakarta.annotation.Resource;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 以追加修订的方式保存共享资源，将取件参数固定到流程定义。 */
@Service
public class UpstreamResourceServiceImpl implements UpstreamResourceService {

    @Resource
    private UpstreamResourceMapper resources;

    @Resource
    private ForgeReleases forges;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private BuildDependencyArchiveService archives;

    @Override
    @Transactional(readOnly = true)
    public ListPage<UpstreamResourceDto> page(String keyword,
        Type type,
        boolean archived,
        int page,
        int pageSize) {
        String search =
            keyword == null || keyword.isBlank() ? null : text(keyword, 240);
        String kind = type == null ? null : type.name();
        return ListPage.read(page,
            pageSize,
            resources.countCurrent(search, kind, archived),
            (offset, limit) ->
                resources
                    .current(search, kind, archived, offset, limit)
                    .stream()
                    .map(this::view)
                    .toList());
    }

    @Override
    @Transactional
    public UpstreamResourceDto save(String id,
        String previous,
        String name,
        Type type,
        Location location) {
        if (type == null || location == null) {
            throw invalid();
        }
        UpstreamResourceDo current =
            id == null ? null : requireCurrent(id, previous);
        if (current != null && !current.getType().equals(type.name())) {
            throw invalid();
        }
        Location checked = validate(type, location);
        return view(insert(id == null ? UUID.randomUUID().toString() : id,
                current == null ? 1 : Math.addExact(current.getRevision(), 1),
                text(name, 120),
                type.name(),
                encode(checked),
                false));
    }

    @Override
    @Transactional
    public void archive(String id, String previous) {
        UpstreamResourceDo current = requireCurrent(id, previous);
        insert(id,
            Math.addExact(current.getRevision(), 1),
            current.getName(),
            current.getType(),
            current.getLocationJson(),
            true);
    }

    /**
     * 在同一条写语句内判定修订与引用，避免校验后又产生新绑定。
     *
     * @param id 资源标识
     * @param revision 确认删除时的最新修订标识
     * @throws UpstreamException 资源不存在、修订无效或仍有引用
     */
    @Override
    @Transactional
    public void delete(String id, String revision) {
        if (revision == null || revision.isBlank()) {
            throw invalid();
        }
        if (resources.deleteIfUnused(id, revision) > 0) {
            return;
        }
        requireRevision(id, revision);
        throw new UpstreamException(UpstreamErrorCode.RESOURCE_IN_USE);
    }

    @Override
    public Step pin(Step step, Step previous) {
        ResourcePin pin =
            step.settings() == null ? null : step.settings().resource();
        if (pin == null) {
            return step;
        }
        if (step.kind() != Kind.RESOURCE ||
            pin.id() == null ||
            pin.revisionId() == null) {
            throw invalid();
        }
        UpstreamResourceDo row = resources.selectById(pin.revisionId());
        if (row == null ||
            !row.getResourceId().equals(pin.id()) ||
            row.isArchived() ||
            !row.getType().equals(step.value())) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_NOT_FOUND);
        }
        ResourcePin saved =
            previous == null || previous.settings() == null
                ? null
                : previous.settings().resource();
        if (saved == null || !row.getId().equals(saved.revisionId())) {
            UpstreamResourceDo current = resources.latest(pin.id());
            if (current == null || current.isArchived()) {
                throw new UpstreamException(UpstreamErrorCode.RESOURCE_REVISION_CONFLICT);
            }
        }
        UpstreamResourceDto resource = view(row);
        Location location = resource.location();
        return step.withResource(new ResourcePin(resource.id(),
                resource.revisionId(),
                resource.revision(),
                resource.name(),
                location.sha256()),
            new ScriptValues(inputs(resource.type(), location), List.of()));
    }

    private List<ValueInput> inputs(Type type, Location location) {
        return switch (type) {
            case SOURCE_ARCHIVE -> List.of(input("repository", location.repository()),
                input("commit", location.commit()));
            case RELEASE -> List.of(input("repository", location.repository()),
                input("tag", location.tag()),
                input("suffix", location.suffix()));
            case ARCHIVE, DIRECT -> List.of(input("url", location.url()),
                input("sha256", location.sha256()));
            case STORED_ARCHIVE -> List.of(input("sha256", location.sha256()));
            case UPLOAD -> List.of(input("artifactId", location.artifactId()));
        };
    }

    private ValueInput input(String name, String value) {
        return new ValueInput(name,
            ValueType.STRING,
            TextNode.valueOf(value),
            null);
    }

    private Location validate(Type type, Location location) {
        return switch (type) {
            case SOURCE_ARCHIVE -> new Location(repository(location.repository()),
                commit(location.commit()),
                null,
                null,
                null,
                null,
                null);
            case RELEASE -> new Location(releaseRepository(location),
                null,
                text(location.tag(), 255),
                text(location.suffix(), 128),
                null,
                digest(location.sha256()),
                null);
            case ARCHIVE, DIRECT -> new Location(null,
                null,
                null,
                null,
                https(location.url()),
                digest(location.sha256()),
                null);
            case STORED_ARCHIVE -> {
                String sha256 = digest(location.sha256());
                archives.describe(sha256);
                yield new Location(null, null, null, null, null, sha256, null);
            }
            case UPLOAD -> {
                String artifact = text(location.artifactId(), 80);
                String sha256 = packages.find(artifact, false).getSha256();
                yield new Location(null,
                    null,
                    null,
                    null,
                    null,
                    sha256,
                    artifact);
            }
        };
    }

    private String text(String value, int max) {
        if (value == null ||
            value.isBlank() ||
            value.length() > max ||
            value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid();
        }
        return value.strip();
    }

    private String https(String value) {
        String address = text(value, 2048);
        try {
            URI uri = URI.create(address);
            if ("https".equalsIgnoreCase(uri.getScheme()) &&
                uri.getHost() != null &&
                uri.getUserInfo() == null &&
                uri.getFragment() == null) {
                return address;
            }
        } catch (IllegalArgumentException error) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_INVALID,
                error);
        }
        throw invalid();
    }

    private String releaseRepository(Location location) {
        String address = https(location.repository());
        if (address.startsWith("https://github.com/")) return repository(address);
        forges.requireNative(address, text(location.tag(), 255));
        return address;
    }

    private String repository(String value) {
        String address = https(value);
        if (!address.matches("(?i)https://github[.]com/[a-z0-9_.-]+/[a-z0-9_.-]+/?")) {
            throw invalid();
        }
        return address;
    }

    private String commit(String value) {
        String commit = text(value, 40).toLowerCase(Locale.ROOT);
        if (!commit.matches("[a-f0-9]{40}")) {
            throw invalid();
        }
        return commit;
    }

    private String digest(String value) {
        String hash = text(value, 64).toLowerCase(Locale.ROOT);
        if (!hash.matches("[a-f0-9]{64}")) {
            throw invalid();
        }
        return hash;
    }

    private UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.RESOURCE_INVALID);
    }

    private UpstreamResourceDo requireCurrent(String id, String previous) {
        UpstreamResourceDo current = requireRevision(id, previous);
        if (current.isArchived()) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_REVISION_CONFLICT);
        }
        return current;
    }

    private UpstreamResourceDo requireRevision(String id, String previous) {
        UpstreamResourceDo current = resources.latest(id);
        if (current == null) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_NOT_FOUND);
        }
        if (!current.getId().equals(previous)) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_REVISION_CONFLICT);
        }
        return current;
    }

    private UpstreamResourceDo insert(String resourceId,
        int version,
        String name,
        String type,
        String location,
        boolean archived) {
        UpstreamResourceDo row = new UpstreamResourceDo();
        row.setId(UUID.randomUUID().toString());
        row.setResourceId(resourceId);
        row.setRevision(version);
        row.setName(name);
        row.setType(type);
        row.setLocationJson(location);
        row.setArchived(archived);
        row.setUpdatedAt(System.currentTimeMillis());
        try {
            resources.insert(row);
        } catch (DuplicateKeyException error) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_REVISION_CONFLICT,
                error);
        }
        return row;
    }

    private String encode(Location location) {
        try {
            return json.writeValueAsString(location);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot store resource location",
                error);
        }
    }

    private UpstreamResourceDto view(UpstreamResourceDo row) {
        try {
            return new UpstreamResourceDto(row.getResourceId(),
                row.getId(),
                row.getRevision(),
                row.getName(),
                Type.valueOf(row.getType()),
                json.readValue(row.getLocationJson(), Location.class),
                row.isArchived(),
                row.getUpdatedAt());
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot read resource location",
                error);
        }
    }
}
