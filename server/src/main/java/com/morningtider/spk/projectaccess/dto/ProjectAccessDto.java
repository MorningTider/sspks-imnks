package com.morningtider.spk.projectaccess.dto;

import java.util.List;

/**
 * 权限和成员视图的最小查询投影，禁止包含原始工作流、日志和连接密钥。
 */
public final class ProjectAccessDto {

    private ProjectAccessDto() {}

    /** 当前用户可见项目。 */
    public record Project(String projectId,
        String name,
        String source,
        String revision,
        String role,
        boolean managed) {}

    /** 仅管理员可见的设备选择项。 */
    public record Target(String deviceId,
        String name,
        String environment,
        boolean terminalEligible) {}

    /** 项目授权。 */
    public record Member(String projectId, String username, String role) {}

    /** 设备清单和终端授权。 */
    public record Grant(String deviceId,
        String username,
        boolean view,
        boolean terminal) {}

    /** 仅返回运行元数据。 */
    public record Run(String id,
        String revision,
        String state,
        long createdAt) {}

    /** 不可变的提交摘要及审核结论。 */
    public record Draft(String id,
        String projectId,
        String revision,
        String digest,
        String creator,
        String status,
        long createdAt,
        String reviewer,
        Long reviewedAt,
        String note) {}

    /** 已通过声明校验的提交。 */
    public record Document(Draft draft, String format, String content) {}

    /** 设备清单不显示监听端口。 */
    public record Installed(String packageId,
        String name,
        String version,
        String status) {}

    /** 仅终端成员可见连接目标，清单成员可见套件及型号。 */
    public record Device(String deviceId,
        String name,
        String environment,
        boolean view,
        boolean terminal,
        String status,
        Long lastSyncAt,
        String host,
        String fallbackHost,
        String username,
        Integer port,
        String fingerprint,
        String model,
        String architecture,
        String dsmVersion,
        List<Installed> packages) {}

    /** 成员草稿提交请求。 */
    public record Submission(String expectedRevision,
        String format,
        String content) {}

    /** 草稿审核决定。 */
    public record Review(String expectedRevision,
        String digest,
        Boolean approved,
        String note) {}
}
