package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.source.scheduling.ExternalSourceSyncScheduler;
import com.morningtider.spk.upstream.scheduling.UpstreamCheckScheduler;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** 配置事务提交后替换变更的触发器，保留未变更触发器的下一次执行时间。 */
@Component
public class PlatformSchedules {

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private UpstreamCheckScheduler upstream;

    @Resource
    private ExternalSourceSyncScheduler catalog;

    @Resource
    private PlatformWarningMonitor warnings;

    @Resource
    private PlatformWebhookService webhooks;

    @Resource
    private TaskScheduler taskScheduler;

    @Value("${platform.upstream.check-cron:-}")
    private String defaultUpstream;

    @Value("${platform.upstream.check-zone:UTC}")
    private String defaultZone;

    @Value("${SPK_EXTERNAL_SOURCE_SYNC_CRON:-}")
    private String defaultCatalog;

    private final Timer check = new Timer("上游检查");
    private final Timer sync = new Timer("第三方源发现");
    private final Timer warningPoll = new Timer("告警巡检");
    private final Timer webhookPoll = new Timer("通知投递");

    /** 服务就绪时恢复已存策略。 */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        refresh();
    }

    /** 只在新修订落库后更新调度。 */
    @TransactionalEventListener(ServicePolicy.class)
    public synchronized void refresh() {
        AutomationSettings snapshot = settings.automation();
        ServicePolicy policy = snapshot.services();
        OperationsPolicy operations = snapshot
            .operations()
            .effective(settings.operationLimits());
        warningPoll.setDelay(operations.warningPollMs(),
            false,
            warnings::check);
        webhookPoll.setDelay(operations.webhookPollMs(),
            true,
            webhooks::deliverPending);
        check.set(policy.upstreamCron(),
            defaultUpstream,
            policy.zone() == null
                ? ZoneId.of(defaultZone)
                : ZoneId.of(policy.zone()),
            upstream::checkProjects);
        sync.set(policy.catalogCron(),
            defaultCatalog,
            policy.zone() == null
                ? ZoneId.systemDefault()
                : ZoneId.of(policy.zone()),
            catalog::discover);
    }

    /** 项目页面与配置页共享同一触发器。 */
    public synchronized TriggerStatus upstreamStatus() {
        return check.status();
    }

    /** 当前进程的实际触发状态。 */
    public synchronized List<TriggerStatus> status() {
        return List.of(check.status(), sync.status());
    }

    /** 显示计划及起始时刻，不将开始误报为成功。 */
    public record TriggerStatus(String name,
        String cron,
        String zone,
        boolean inherited,
        Instant last,
        Instant next) {}

    private final class Timer {

        private final String name;
        private String cron;
        private ZoneId zone;
        private boolean inherited;
        private volatile Instant last;
        private ScheduledFuture<?> handle;
        private long generation;
        private long delayMillis;
        private boolean running;

        Timer(String name) {
            this.name = name;
        }

        synchronized void set(String override,
            String fallback,
            ZoneId requested,
            Runnable work) {
            inherited = override == null;
            String expression = inherited ? fallback : override;
            if (expression.equals(cron) && requested.equals(zone)) return;
            long current = ++generation;
            if (handle != null) handle.cancel(false);
            cron = expression;
            zone = requested;
            handle = "-".equals(cron)
                ? null
                : taskScheduler.schedule(() -> run(current, work),
                      new CronTrigger(cron, zone));
        }

        // 通知仅在平台首次启动时立即投递，修改间隔不会提前触发投递。
        synchronized void setDelay(long millis,
            boolean immediate,
            Runnable work) {
            if (handle != null && delayMillis == millis) return;
            long current = ++generation;
            Duration delay = Duration.ofMillis(millis);
            Instant first = Instant.now();
            if (!immediate || handle != null) first = first.plus(delay);
            if (handle != null) handle.cancel(false);
            delayMillis = millis;
            handle = taskScheduler.scheduleWithFixedDelay(() -> run(current, work),
                first,
                delay);
        }

        private void run(long current, Runnable work) {
            synchronized (this) {
                if (current != generation || running) return;
                running = true;
                last = Instant.now();
            }
            try {
                work.run();
            } finally {
                synchronized (this) {
                    running = false;
                }
            }
        }

        TriggerStatus status() {
            Instant next =
                handle == null
                    ? null
                    : Instant.now()
                          .plusNanos(Math.max(0, handle.getDelay(TimeUnit.NANOSECONDS)))
                          .plusMillis(500)
                          .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
            return new TriggerStatus(name,
                cron,
                zone == null ? null : zone.getId(),
                inherited,
                last,
                next);
        }
    }
}
