package com.morningtider.spk.portable.dto;

import java.util.List;
import java.util.Map;

/**
 * 流水线模板与声明文件共享的请求和展示数据。
 */
public final class TransferDto {

    private TransferDto() {}

    /**
     * 调用者上传的文件内容和显式格式。
     */
    public record File(String content, String format) {}

    /**
     * 每个引用采用稳定的 JSON 指针定位。
     */
    public record Slot(String key, String kind, String node, String label) {}

    /**
     * 摘要只覆盖规范化的声明，不随序列化格式变化。
     */
    public record Document(String format,
        String content,
        String digest,
        String source,
        List<Slot> slots) {}

    /**
     * 发布同名模板的下一版本，首次发布使用上个版本号 0。
     */
    public record Publication(String projectId,
        String name,
        String description,
        int previousVersion,
        String expectedDigest) {}

    /**
     * 已发布的模板版本。
     */
    public record Template(String id,
        String name,
        String description,
        int version,
        String source,
        String digest,
        String creator,
        long createdAt) {}

    /**
     * 导入目标和显式绑定，保存草稿时必须核对现有项目修订。
     */
    public record Request(String projectId,
        String format,
        String content,
        Map<String, String> bindings,
        String templateId,
        String expectedRevision) {}

    /**
     * 只报告变更位置，避免比较结果回显敏感值。
     */
    public record Change(String path, String kind) {}

    /**
     * 预览可移植性、目标项目校验与当前配置差异。
     */
    public record Preview(boolean valid,
        String revision,
        String digest,
        List<Slot> slots,
        List<String> missing,
        List<String> issues,
        List<Change> changes,
        List<String> warnings) {}

    /**
     * 独立草稿不登记触发器，不生成活动修订。
     */
    public record Draft(String id,
        String projectId,
        String templateId,
        String revision,
        String digest,
        String creator,
        long createdAt) {}
}
