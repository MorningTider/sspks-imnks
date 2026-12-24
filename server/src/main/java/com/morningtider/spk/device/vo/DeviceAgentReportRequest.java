package com.morningtider.spk.device.vo;

import java.util.List;

/**
 * 固定能力及可选采集结果，仅供已配对的客户端提交。
 */
public record DeviceAgentReportRequest(List<String> capabilities,
    Long capturedAt,
    String inventory) {
    @Override
    public String toString() {
        return "Agent 只读采集结果";
    }
}
