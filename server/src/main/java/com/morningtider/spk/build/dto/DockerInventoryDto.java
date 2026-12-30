package com.morningtider.spk.build.dto;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 受管池按主机上报的有界 Docker 采样，不包含容器参数、目录或环境变量。 */
public record DockerInventoryDto(long sampledAt,
    List<Container> containers,
    List<LocalImage> images,
    Long cacheBytes,
    String status) {
    private static final Pattern IMAGE = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Set<String> STATES = Set.of("created",
        "restarting",
        "running",
        "removing",
        "paused",
        "exited",
        "dead");
    private static final long MAX_BYTES = 1L << 55;

    /** 仅已确认属于当前池的容器可纳入统计。 */
    public record Container(String id,
        String projectId,
        String taskId,
        String role,
        String state,
        String imageId) {}

    /** managed 标识 Worker 确认归属的无标签试构建镜像。 */
    public record LocalImage(String imageId,
        Long bytes,
        Long backupBytes,
        List<String> projectIds,
        long lastUsedAt,
        boolean managed,
        String reference,
        boolean builder,
        boolean incompleteHistory) {}

    /** 终态只允许成功、拒绝或执行失败。 */
    public record Receipt(String id, String state, String imageId) {}

    /** 缺测应保留未知状态，不能把不完整的采样作为回收授权。 */
    public boolean valid(long now) {
        if (sampledAt <= 0 ||
            sampledAt > now + 10000 ||
            containers == null ||
            images == null ||
            !size(cacheBytes) ||
            status == null ||
            !Set.of("READY", "PARTIAL", "UNAVAILABLE").contains(status)) return false;
        Set<String> seen = new HashSet<>();
        for (LocalImage image : images) {
            if (image == null ||
                !imageId(image.imageId()) ||
                !seen.add(image.imageId()) ||
                image.reference() == null ||
                image.lastUsedAt() <= 0 ||
                image.lastUsedAt() > now + 10000 ||
                !size(image.bytes()) ||
                !size(image.backupBytes()) ||
                image.projectIds() == null ||
                new HashSet<>(image.projectIds()).size() !=
                    image.projectIds().size() ||
                image
                    .projectIds()
                    .stream()
                    .anyMatch(id -> id == null || !ID.matcher(id).matches())) return false;
        }
        for (Container item : containers) {
            if (item == null ||
                item.id() == null ||
                !item.id().matches("[0-9a-f]{64}") ||
                !seen.add(item.id()) ||
                !imageId(item.imageId()) ||
                item.state() == null ||
                !STATES.contains(item.state()) ||
                !("builder".equals(item.role()) || "step".equals(item.role())) ||
                (item.projectId() != null &&
                    !ID.matcher(item.projectId()).matches()) ||
                (item.taskId() != null && !ID.matcher(item.taskId()).matches())) return false;
        }
        return true;
    }

    private static boolean size(Long value) {
        return value == null || (value >= 0 && value < MAX_BYTES);
    }

    /** 只接受完整的本地 Docker 镜像标识。 */
    public static boolean imageId(String value) {
        return value != null && IMAGE.matcher(value).matches();
    }
}
