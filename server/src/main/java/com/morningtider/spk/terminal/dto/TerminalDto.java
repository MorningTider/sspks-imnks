package com.morningtider.spk.terminal.dto;

/** 仅向本次已授权浏览器返回的会话数据。 */
public record TerminalDto(String id,
    String host,
    byte[] output,
    boolean ended) {
    /** 每次建立 Shell 单独校验，授权仅用于这一台设备和当前登录会话。 */
    public record Authorization(String password,
        String host,
        String username,
        int port,
        String environment,
        String fingerprint,
        boolean productionConfirmed) {
        @Override
        public String toString() {
            return "终端授权（已隐藏）";
        }
    }

    /** 审计记录按独立标识撤销，不能用该标识读写终端。 */
    public record Audit(String id,
        String actor,
        String target,
        String environment,
        long startedAt,
        Long endedAt,
        String outcome) {}
}
