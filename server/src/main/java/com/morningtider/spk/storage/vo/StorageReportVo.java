package com.morningtider.spk.storage.vo;

import com.morningtider.spk.storage.dto.StorageReportDto;
import com.morningtider.spk.storage.dto.StorageReportDto.Allocation;
import com.morningtider.spk.storage.dto.StorageReportDto.Node;
import com.morningtider.spk.storage.dto.StorageReportDto.Policy;
import com.morningtider.spk.storage.dto.StorageReportDto.Thresholds;
import com.morningtider.spk.storage.dto.StorageReportDto.Usage;
import java.util.List;

/** 管理台盘点响应，仅包含汇总数据和策略。 */
public record StorageReportVo(long sampledAt,
    Thresholds thresholds,
    List<Usage> usage,
    List<Allocation> allocations,
    List<Node> nodes,
    int logDays,
    long expiredLogs,
    long expiredLogBytes,
    List<Policy> policies) {
    /**
     * 转换为管理台响应。
     *
     * @param report 容量盘点
     * @return 汇总视图
     */
    public static StorageReportVo from(StorageReportDto report) {
        return new StorageReportVo(report.sampledAt(),
            report.thresholds(),
            report.usage(),
            report.allocations(),
            report.nodes(),
            report.logDays(),
            report.expiredLogs(),
            report.expiredLogBytes(),
            report.policies());
    }
}
