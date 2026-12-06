package com.morningtider.spk.build.dto;

import java.util.List;

/**
 * Worker 需要挂载的输入名和脚本输出文件要求。
 */
public record BuildScriptFilesDto(boolean output, List<String> inputs) {
    /** 已固定的同一次流水线中的上游构建文件。 */
    public record Source(String name, String taskId) {}

    /** 文件字节及完整性校验摘要。 */
    public record Content(byte[] bytes, String sha256) {}
}
