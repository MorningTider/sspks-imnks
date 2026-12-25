package com.morningtider.spk.acceptance.dto;

/**
 * 提供给流水线的汇总结论，仅所有目标都有新鲜且匹配的证据时才能通过。
 */
public record AcceptanceStatus(String state, String message) {
    /**
     * 预检和实机检查只记录脱敏的预期与实测结果。
     */
    public record Check(String item,
        String expected,
        String actual,
        String verdict) {}
}
