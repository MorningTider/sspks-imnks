package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.build.dto.DockerInventoryDto;
import com.morningtider.spk.build.dto.DockerInventoryDto.Container;
import com.morningtider.spk.build.dto.DockerInventoryDto.LocalImage;
import com.morningtider.spk.build.entity.WorkerPoolDo;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.Action;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.Prepared;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.ProjectCache;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.Task;
import com.morningtider.spk.build.mapper.BuildImageLifecycleMapper.Use;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.ContainerDetail;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Image;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Pool;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Project;
import com.morningtider.spk.platform.dto.AutomationSettings.Environment;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** 一次事务内重建镜像依赖图。所有修订均参与保护，目录最近五十条仅用于展示。 */
final class ImageLifetimeSnapshot {

    static final long RESULT_WINDOW = Duration.ofMinutes(5).toMillis();
    private static final int RETENTION_DAYS = 7;
    private static final long MAX_AGE = Duration.ofMinutes(2).toMillis();
    private final Map<String, Usage> usage = new TreeMap<>();
    private final Map<String, Artifact> images = new TreeMap<>();
    private final Map<String, String> actualIds = new HashMap<>();
    private final List<Pool> pools = new ArrayList<>();
    private boolean complete;

    ImageLifetimeSnapshot(long now,
        String checking,
        BuildImageLifecycleMapper mapper,
        List<UpstreamProjectDo> projects,
        List<Environment> environments,
        List<WorkerPoolDo> hosts,
        Map<String, DockerInventoryDto> samples) {
        for (UpstreamProjectDo project : projects)
            project(project.getId()).name = project.getName();
        for (Prepared ready : mapper.prepared()) {
            if (DockerInventoryDto.imageId(ready.actualImageId())) actualIds.put(ready.image(), ready.actualImageId());
            Artifact item = image(ready.image());
            item.prepared = ready.updatedAt();
            item.reasons.add("镜像准备记录");
        }
        for (Environment env : environments)
            image(env.image()).reasons.add("环境预设");
        for (Use use : mapper.references()) {
            Artifact item = image(use.image());
            item.reasons.add(use.reason());
            item.locks += use.locks();
            item.current += use.currentLocks();
            if (use.projectId() != null) {
                Usage project = project(use.projectId());
                item.projects.add(use.projectId());
                project.images.add(use.image());
                project.locks += use.locks();
                project.current += use.currentLocks();
            }
        }
        for (Task task : mapper.tasks()) {
            Usage project = project(task.projectId());
            project.tasks.add(task.id());
            if (task.active()) project.active.add(task.id());
            if (!task.image().contains("sha256:")) continue;
            if (task.observed()) project.observed.add(task.image());
            else project.images.add(task.image());
            Artifact item = image(task.image());
            item.projects.add(task.projectId());
            if (task.active()) item.active.add(task.id());
            item.reasons.add(task.active() ? "在途构建" : "历史任务或执行记录");
        }
        for (ProjectCache cache : mapper.projectCaches())
            project(cache.projectId()).cache = cache;
        complete = !hosts.isEmpty();
        for (WorkerPoolDo host : hosts)
            record(host, samples.get(host.getHostId()), now);
        for (Action row : mapper.latest()) {
            Artifact item = image(row.imageId());
            boolean pending =
                row.state().equals("QUEUED") ||
                row.state().equals("DISPATCHED");
            item.state =
                pending && row.updatedAt() < now - RESULT_WINDOW
                    ? "EXPIRED"
                    : row.state();
            if (pending &&
                !"EXPIRED".equals(item.state) &&
                !row.id().equals(checking)) item.reasons.add("已申请回收");
            if ("SUCCEEDED".equals(row.state()) &&
                row.lastUsedAt() >= item.prepared) item.reasons.add("已回收");
        }
        boolean busy = mapper.busy();
        for (Artifact item : images.values()) {
            if (item.owner == null) item.reasons.add("无受管试构建镜像归属证明");
            if (!complete) item.reasons.add("主机采样缺失、过期或不完整");
            if (item.owner == null) continue;
            if (item.prepared <= 0 ||
                now - item.prepared < Duration.ofDays(RETENTION_DAYS).toMillis()) {
                item.reasons.add("最后使用时间未知或未满保留期");
            }
            if (busy) item.reasons.add("存在在途任务");
            if (item.reasons.isEmpty()) item.reasons.addAll(mapper.referencesTo(item.id));
        }
    }

    private Usage project(String id) {
        return usage.computeIfAbsent(id, key -> new Usage());
    }

    private Artifact image(String reference) {
        String id = actualIds.getOrDefault(reference, reference);
        return images.computeIfAbsent(id, key ->
            new Artifact(reference,
                DockerInventoryDto.imageId(key) ? key : null));
    }

    private void record(WorkerPoolDo host,
        DockerInventoryDto sample,
        long now) {
        String status =
            sample == null
                ? "UNAVAILABLE"
                : now - sample.sampledAt() > MAX_AGE ||
                    now - host.getLastSeen() > MAX_AGE
                  ? "STALE"
                  : sample.status();
        boolean ready = "READY".equals(status);
        complete &= ready;
        pools.add(new Pool(host.getPool(),
                host.getHostId(),
                sample == null ? null : sample.sampledAt(),
                status,
                ready ? sample.cacheBytes() : null,
                ready ? sample.containers().size() : null));
        if (sample == null || "UNAVAILABLE".equals(status)) return;
        Map<String, Set<String>> localProjects = new HashMap<>();
        for (Container container : sample.containers()) {
            Artifact item = image(container.imageId());
            item.reasons.add("存在容器引用");
            if (container.projectId() == null) continue;
            localProjects
                .computeIfAbsent(container.imageId(), key -> new TreeSet<>())
                .add(container.projectId());
            Usage project = project(container.projectId());
            project.observed.add(container.imageId());
            item.projects.add(container.projectId());
            project.containers.add(new ContainerDetail(container.id(),
                    container.imageId(),
                    container.state(),
                    container.role(),
                    container.taskId()));
            if ("running".equals(container.state())) project.running++;
            if (container.taskId() != null &&
                project.tasks.contains(container.taskId()) &&
                !project.active.contains(container.taskId())) project.residual++;
        }
        for (LocalImage local : sample.images()) {
            Artifact item = image(local.imageId());
            if (item.sampled) item.reasons.add("多个主机报告相同镜像");
            item.sampled = true;
            if (local.builder()) item.reasons.add("BuildKit 后台镜像");
            if (local.incompleteHistory()) item.reasons.add("旧版镜像使用记录不完整");
            item.prepared = Math.max(item.prepared, local.lastUsedAt());
            if (local.managed() &&
                local.imageId().equals(local.reference()) &&
                local.bytes() != null &&
                local.projectIds().size() == 1) {
                item.owner = host;
            }
            if (local.backupBytes() == null || local.backupBytes() > 0) item.reasons.add("备份存在或无法核验");
            if (!ready) continue;
            item.sizes.add(local);
            // 仅向本主机观测到的项目计入这一份占用，不向其他主机累计的引用重复分摊。
            Set<String> observed = localProjects.computeIfAbsent(local.imageId(),
                key -> new TreeSet<>());
            observed.addAll(local.projectIds());
            for (String id : observed) {
                item.projects.add(id);
                project(id).observed.add(local.imageId());
                project(id).sizes.add(local);
            }
        }
    }

    WorkerPoolDo eligibleOwner(String imageId, long lastUsedAt) {
        Artifact item = images.get(imageId);
        if (item == null ||
            !item.reasons.isEmpty() ||
            item.prepared != lastUsedAt) return null;
        return item.owner;
    }

    BuildImageLifecycleVo view() {
        List<Project> entries = new ArrayList<>();
        usage.forEach((id, p) ->
            entries.add(new Project(id,
                    p.name,
                    List.copyOf(p.images),
                    p.tasks.size(),
                    p.active.size(),
                    List.copyOf(p.observed),
                    p.locks,
                    p.current,
                    complete ? p.containers.size() : null,
                    complete ? p.running : null,
                    complete ? p.residual : null,
                    complete ? p.sizes.imageBytes() : null,
                    complete ? p.sizes.backupBytes() : null,
                    complete ? List.copyOf(p.containers) : null,
                    p.cache == null ? null : p.cache.hits(),
                    p.cache == null ? null : p.cache.misses())));
        return new BuildImageLifecycleVo(RETENTION_DAYS,
            images.values().stream().map(Artifact::view).toList(),
            entries,
            pools);
    }

    private static final class Sizes {

        private long bytes;
        private long backup;
        private boolean unknown;
        private boolean missing;
        private boolean sampled;

        void add(LocalImage local) {
            sampled = true;
            if (local.bytes() == null || Long.MAX_VALUE - bytes < local.bytes()) unknown = true;
            else bytes += local.bytes();
            if (local.backupBytes() == null ||
                Long.MAX_VALUE - backup < local.backupBytes()) missing = true;
            else backup += local.backupBytes();
        }

        Long imageBytes() {
            return sampled && !unknown ? bytes : null;
        }

        Long backupBytes() {
            return sampled && !missing ? backup : null;
        }
    }

    private static final class Usage {

        private String name;
        private int locks;
        private int current;
        private final List<ContainerDetail> containers = new ArrayList<>();
        private ProjectCache cache;
        private int running;
        private int residual;
        private final Set<String> images = new TreeSet<>();
        private final Set<String> tasks = new TreeSet<>();
        private final Set<String> active = new TreeSet<>();
        private final Set<String> observed = new TreeSet<>();
        private final Sizes sizes = new Sizes();
    }

    private static final class Artifact {

        private final String reference;
        private final String id;
        private int locks;
        private int current;
        private long prepared;
        private WorkerPoolDo owner;
        private boolean sampled;
        private String state;
        private final Set<String> projects = new TreeSet<>();
        private final Set<String> active = new TreeSet<>();
        private final Set<String> reasons = new TreeSet<>();
        private final Sizes sizes = new Sizes();

        Artifact(String reference, String id) {
            this.reference = reference;
            this.id = id;
        }

        Image view() {
            return new Image(reference,
                id,
                projects.size(),
                locks,
                current,
                active.size(),
                prepared == 0 ? null : prepared,
                List.copyOf(reasons),
                reasons.isEmpty(),
                sizes.imageBytes(),
                sizes.backupBytes(),
                state);
        }
    }
}
