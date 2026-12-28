package com.morningtider.spk.storage.component;

import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor.DockerObservation;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.storage.dto.StorageReportDto.Docker;
import com.morningtider.spk.storage.dto.StorageReportDto.Node;
import com.morningtider.spk.storage.dto.StorageReportDto.Thresholds;
import com.morningtider.spk.storage.entity.StorageRows.Limits;
import com.morningtider.spk.storage.mapper.StorageMapper;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 每轮告警仅查询文件系统可用空间和既有 Worker 上报，目录盘点只在管理员打开页面时运行。 */
@Component
public class StorageMonitor {

    private static final long DOCKER_FRESHNESS = Duration.ofMinutes(10).toMillis();

    @Resource
    private StorageMapper mapper;

    @Resource
    private BuildEnvironmentMonitor workers;

    @Value("${platform.storage}")
    private String storage;

    @Value("${SPK_BUILD_IMAGE_ARCHIVES:}")
    private String images;

    @Value("${SPK_BUILD_DEPENDENCY_ARCHIVES:}")
    private String dependencies;

    @Value("${SSPKS_BACKUP_ROOT:}")
    private String backups;

    /** 本地路径仅在内部使用。 */
    public record Volume(String kind,
        String label,
        Path path,
        Long totalBytes,
        Long freeBytes,
        int minimumGib,
        boolean low,
        String note) {}

    /** @return 当前容量阈值，未配置时默认关闭新增告警 */
    public Thresholds thresholds() {
        Limits row = mapper.limits();
        return row == null
            ? new Thresholds(0, 0, 0)
            : new Thresholds(row.volumeGib(), row.workerGib(), row.revision());
    }

    /**
     * 按现有告警机制上报空间不足与目录不可用，不重复告警既有依赖阈值。
     *
     * @param cacheMinimum 依赖缓存原有告警下限
     * @return 需要打开或保持的告警
     */
    public List<OperationalWarning> warnings(int cacheMinimum) {
        Thresholds limits = thresholds();
        List<OperationalWarning> alerts = new ArrayList<>();
        List<Volume> watched =
            limits.volumeGib() > 0
                ? volumes(limits, cacheMinimum)
                : List.of(volume("DEPENDENCY",
                          "依赖缓存",
                          dependencies,
                          cacheMinimum));
        for (Volume volume : watched) {
            String label = "DEPENDENCY".equals(volume.kind())
                ? "依赖归档"
                : volume.label();
            if (volume.low()) {
                alerts.add(new OperationalWarning("CACHE_LOW",
                        label,
                        volume.minimumGib()));
            } else if (volume.freeBytes() == null && volume.path() != null) {
                alerts.add(new OperationalWarning("CACHE_UNAVAILABLE", label, 1));
            }
        }
        if (limits.workerGib() > 0) {
            for (Node worker : nodes(limits)) {
                if (worker.low()) alerts.add(new OperationalWarning("CACHE_LOW",
                        "Worker " + worker.name(),
                        limits.workerGib()));
            }
        }
        return alerts;
    }

    /**
     * 读取各存储目录所在卷。多个目录可以在同一卷上，容量不跨目录相加。
     *
     * @param limits 已保存的阈值
     * @param cacheMinimum 依赖归档采用两项阈值的较大值
     * @return 各目录可用空间
     */
    public List<Volume> volumes(Thresholds limits, int cacheMinimum) {
        int min = limits.volumeGib();
        return List.of(artifactVolume(min),
            volume("DEPENDENCY",
                "依赖缓存",
                dependencies,
                Math.max(cacheMinimum, min)),
            volume("IMAGE", "镜像归档", images, min),
            volume("BACKUP", "平台备份", backups, min),
            volume("DATABASE", "平台数据库", mapper.database(), min));
    }

    /**
     * 单独查询制品目录所在卷，无需盘点文件或读取数据库。
     *
     * @param minimum 可用空间告警阈值，传零仅采集容量
     * @return 制品卷容量，目录不可读时容量为空
     */
    public Volume artifactVolume(int minimum) {
        return volume("SPK", "SPK 制品", storage, minimum);
    }

    private Volume volume(String kind, String label, String path, int minimum) {
        if (path == null || path.isBlank()) return new Volume(kind,
            label,
            null,
            null,
            null,
            minimum,
            false,
            "未配置本地目录");
        Path root = null;
        try {
            root = Path.of(path);
            if (("SPK".equals(kind) || root.isAbsolute()) &&
                ("DATABASE".equals(kind)
                    ? Files.isRegularFile(root, LinkOption.NOFOLLOW_LINKS)
                    : Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) &&
                Files.isReadable(root)) {
                FileStore fileStore = Files.getFileStore(root);
                long total = fileStore.getTotalSpace();
                long free = fileStore.getUsableSpace();
                return new Volume(kind,
                    label,
                    root,
                    total,
                    free,
                    minimum,
                    below(free, minimum),
                    "");
            }
        } catch (InvalidPathException
            | IOException
            | SecurityException ignored) {
            // 不向管理台暴露具体路径和权限异常原文。
        }
        return new Volume(kind,
            label,
            root,
            null,
            null,
            minimum,
            false,
            "位置不可用或不可读");
    }

    /**
     * 复用节点的工作区预检，不读取远程文件系统。
     *
     * @param limits 资源告警阈值
     * @return 当前进程见过的 Worker
     */
    public List<Node> nodes(Thresholds limits) {
        long now = System.currentTimeMillis();
        return workers
            .workers()
            .stream()
            .map(worker -> {
                Check check = worker.check();
                boolean stale =
                    worker.checkedAt() == null ||
                    now - worker.checkedAt() > 90000;
                Long free = check == null ? null : check.freeBytes();
                return new Node(worker.name(),
                    worker.targetPlatform(),
                    worker.checkedAt(),
                    free,
                    check == null ? null : check.availableMemoryBytes(),
                    check == null ? null : check.minimumFreeBytes(),
                    stale,
                    !stale && free != null && below(free, limits.workerGib()),
                    docker(worker.name(), now));
            })
            .toList();
    }

    private Docker docker(String name, long now) {
        DockerObservation sample = workers.docker(name);
        if (sample == null) return null;
        DockerUsage usage = sample.usage();
        return new Docker(usage.status(),
            usage.engine(),
            usage.imageBytes(),
            usage.cacheBytes(),
            usage.reclaimableBytes(),
            sample.checkedAt(),
            sample.checkedAt() != null &&
                now - sample.checkedAt() > DOCKER_FRESHNESS);
    }

    private boolean below(long bytes, int minimum) {
        return bytes < (long) minimum * 1024 * 1024 * 1024;
    }
}
