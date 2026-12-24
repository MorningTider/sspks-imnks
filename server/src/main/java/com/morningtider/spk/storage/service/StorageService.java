package com.morningtider.spk.storage.service;

import com.morningtider.spk.repository.service.RepositoryRetentionService.Preview;
import com.morningtider.spk.storage.dto.StorageReportDto;
import com.morningtider.spk.storage.dto.StorageReportDto.Thresholds;

/** 本地制品盘点和容量告警，不提供删除入口。 */
public interface StorageService {
    /** @return 最近采集的盘点结果 */
    StorageReportDto report();

    /**
     * 使用套件当前保留策略预演清理。
     *
     * @param packageId 套件标识
     * @return 预估可清理的历史文件
     */
    Preview preview(String packageId);

    /**
     * 更新阈值，原有清理计划不变。
     *
     * @param limits 设置与原始修订号
     * @param user 操作账号
     * @return 最新版本
     */
    Thresholds save(Thresholds limits, String user);
}
