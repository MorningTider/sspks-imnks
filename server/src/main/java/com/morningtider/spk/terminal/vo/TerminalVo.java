package com.morningtider.spk.terminal.vo;

import com.morningtider.spk.terminal.dto.TerminalDto;

/** 向本次连接返回的原始终端字节，通过 JSON 的 Base64 编码传输。 */
public record TerminalVo(String id, String host, byte[] output, boolean ended) {
    /** 重新认证工作台身份并核对目标，生产环境需单独确认。 */
    public record Open(String password,
        String host,
        String username,
        int port,
        String environment,
        String fingerprint,
        boolean productionConfirmed) {
        /**
         * 提取本次操作的身份和目标确认。
         *
         * @return 仅供重新认证的请求
         */
        public TerminalDto.Authorization authorization() {
            return new TerminalDto.Authorization(password,
                host,
                username,
                port,
                environment,
                fingerprint,
                productionConfirmed);
        }

        @Override
        public String toString() {
            return "终端授权（已隐藏）";
        }
    }

    /** 用户输入和终端视口，不进入日志。 */
    public record Input(String id, int cols, int rows, String input) {
        @Override
        public String toString() {
            return "终端输入（已隐藏）";
        }
    }

    /** 断开浏览器自己的会话。 */
    public record Close(String id) {}

    /** 终端审计不包含会话令牌。 */
    public record Audit(String id,
        String actor,
        String target,
        String environment,
        long startedAt,
        Long endedAt,
        String outcome) {}
}
