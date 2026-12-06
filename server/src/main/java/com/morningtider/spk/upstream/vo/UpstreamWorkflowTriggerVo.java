package com.morningtider.spk.upstream.vo;

/**
 * 管理端查看入口状态，同一次生成响应可包含新令牌。
 */
public record UpstreamWorkflowTriggerVo(boolean enabled, String token) {
    /** 返回给外部调用方的运行标识和状态。 */
    public record Receipt(String id, String state) {}
}
