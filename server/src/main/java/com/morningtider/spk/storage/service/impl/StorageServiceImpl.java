package com.morningtider.spk.storage.service.impl;

import com.morningtider.spk.platform.dto.RuntimePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.service.RepositoryRetentionService;
import com.morningtider.spk.repository.service.RepositoryRetentionService.Preview;
import com.morningtider.spk.storage.component.StorageMonitor;
import com.morningtider.spk.storage.dto.StorageReportDto;
import com.morningtider.spk.storage.dto.StorageReportDto.Policy;
import com.morningtider.spk.storage.dto.StorageReportDto.Thresholds;
import com.morningtider.spk.storage.dto.StorageReportDto.Usage;
import com.morningtider.spk.storage.entity.StorageRows.Limits;
import com.morningtider.spk.storage.entity.StorageRows.Logs;
import com.morningtider.spk.storage.exception.StorageErrorCode;
import com.morningtider.spk.storage.exception.StorageException;
import com.morningtider.spk.storage.mapper.StorageMapper;
import com.morningtider.spk.storage.service.StorageService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 按需盘点，严格限制为单个并发目录扫描。 */
@Service
public class StorageServiceImpl implements StorageService {

    private final AtomicBoolean scanning = new AtomicBoolean();

    @Resource
    private StorageMapper mapper;

    @Resource
    private StorageMonitor monitor;

    @Resource
    private RepositoryRetentionService retention;

    @Resource
    private PlatformSettingsService settings;

    @Value("${SPK_BUILD_LOG_RETENTION_DAYS:30}")
    private int retentionDays;

    @Override
    public StorageReportDto report() {
        if (!scanning.compareAndSet(false, true)) throw new StorageException(StorageErrorCode.BUSY);
        try {
            Instant now = Instant.now();
            RuntimePolicy policy = settings.automation().runtime();
            int days =
                policy.logDays() == null ? retentionDays : policy.logDays();
            Thresholds thresholds = monitor.thresholds();
            List<Logs> logs = mapper.logs(now.minus(days, ChronoUnit.DAYS).toString());
            StorageInventory inventory = new StorageInventory(mapper.owners(),
                logs);
            List<Usage> usage = new ArrayList<>();
            monitor
                .volumes(thresholds, policy.warnings().cacheFreeGiB())
                .forEach(volume -> usage.add(inventory.measure(volume)));
            usage.add(new Usage("LOG",
                    "构建日志",
                    logs.stream().mapToLong(Logs::bytes).sum(),
                    logs.stream().mapToLong(Logs::entries).sum(),
                    null,
                    null,
                    0,
                    false,
                    "已包含在数据库中"));
            List<Policy> policies = mapper
                .retention()
                .stream()
                .map(row ->
                    new Policy(row.packageId(),
                        row.displayName(),
                        row.enabled(),
                        row.keepHistory(),
                        row.minimumAgeDays(),
                        row.dailyTime(),
                        row.lastRunAt(),
                        row.lastDeleted(),
                        row.lastFailed(),
                        row.deletedBytes()))
                .toList();
            return new StorageReportDto(now.toEpochMilli(),
                thresholds,
                usage,
                inventory.allocations(),
                monitor.nodes(thresholds),
                days,
                logs.stream().mapToLong(Logs::expired).sum(),
                logs.stream().mapToLong(Logs::expiredBytes).sum(),
                policies);
        } finally {
            scanning.set(false);
        }
    }

    @Override
    public Preview preview(String packageId) {
        return retention.preview(packageId,
            retention.status(packageId).policy());
    }

    @Override
    @Transactional
    public Thresholds save(Thresholds limits, String user) {
        if (limits.revision() < 0 ||
            limits.volumeGib() < 0 ||
            limits.volumeGib() > 1048576 ||
            limits.workerGib() < 0 ||
            limits.workerGib() > 1048576) {
            throw new StorageException(StorageErrorCode.INVALID);
        }
        if (mapper.save(new Limits(limits.volumeGib(),
                    limits.workerGib(),
                    limits.revision()),
                user) != 1) {
            throw new StorageException(StorageErrorCode.CONFLICT);
        }
        return monitor.thresholds();
    }
}
