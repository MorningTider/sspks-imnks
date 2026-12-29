package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.OperationFixtures;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.source.scheduling.ExternalSourceSyncScheduler;
import com.morningtider.spk.upstream.scheduling.UpstreamCheckScheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

/** 记录调度器收到的触发器，用回调验证换代和重复提交，不等待真实时间。 */
class PlatformSchedulesTest {

    private record Poll(Runnable task,
        Instant first,
        Duration interval,
        ScheduledFuture<?> handle) {}

    @Test
    void reschedulesChangedIntervalOnlyAndIgnoresObsoleteTriggers() {
        PlatformSettingsService settings = OperationFixtures.settings(4096);
        PlatformWarningMonitor warnings = mock(PlatformWarningMonitor.class);
        PlatformWebhookService webhooks = mock(PlatformWebhookService.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        List<Poll> polls = new ArrayList<>();
        doAnswer(call -> {
            ScheduledFuture<?> handle = mock(ScheduledFuture.class);
            polls.add(new Poll(call.getArgument(0),
                    call.getArgument(1),
                    call.getArgument(2),
                    handle));
            return handle;
        })
            .when(scheduler)
            .scheduleWithFixedDelay(any(Runnable.class),
                any(Instant.class),
                any(Duration.class));
        PlatformSchedules schedules = new PlatformSchedules();
        ReflectionTestUtils.setField(schedules, "settings", settings);
        ReflectionTestUtils.setField(schedules, "warnings", warnings);
        ReflectionTestUtils.setField(schedules, "webhooks", webhooks);
        ReflectionTestUtils.setField(schedules, "taskScheduler", scheduler);
        ReflectionTestUtils.setField(schedules,
            "upstream",
            mock(UpstreamCheckScheduler.class));
        ReflectionTestUtils.setField(schedules,
            "catalog",
            mock(ExternalSourceSyncScheduler.class));
        ReflectionTestUtils.setField(schedules, "defaultZone", "UTC");
        ReflectionTestUtils.setField(schedules, "defaultUpstream", "-");
        ReflectionTestUtils.setField(schedules, "defaultCatalog", "-");
        schedules.start();
        schedules.refresh();
        assertEquals(2, polls.size());
        assertEquals(Duration.ofSeconds(60), polls.getFirst().interval());
        assertEquals(Duration.ofSeconds(30), polls.get(1).interval());
        assertTrue(polls.getFirst().first().isAfter(polls.get(1).first()));

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode draft = mapper.valueToTree(AutomationSettings.defaults());
        draft.putObject("operations").put("webhookPollMs", 9000);
        when(settings.automation()).thenReturn(mapper.convertValue(draft, AutomationSettings.class));
        Instant changed = Instant.now();
        schedules.refresh();
        assertEquals(3, polls.size());
        verify(polls.getFirst().handle(), never()).cancel(false);
        verify(polls.get(1).handle()).cancel(false);
        assertEquals(Duration.ofSeconds(9), polls.getLast().interval());
        assertFalse(polls.getLast().first().isBefore(changed.plusSeconds(9)));
        polls.get(1).task().run();
        verifyNoInteractions(webhooks);
        polls.get(2).task().run();
        verify(webhooks).deliverPending();
        polls.getFirst().task().run();
        verify(warnings).check();
    }

    @Test
    void deploymentDefaultsLoadWithoutBootConversionInTheRecoveryContext() {
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext()) {
            TestPropertyValues.of("SPK_TOOLCHAIN_CACHE_MINUTES=0",
                "SPK_TOOLCHAIN_OFFLINE_HOURS=175",
                "SPK_WARNING_POLL_MS=25000",
                "SPK_WEBHOOK_POLL_MS=PT12S").applyTo(context);
            context.register(DeploymentOperations.class);
            context.refresh();
            OperationsPolicy baseline = context
                .getBean(DeploymentOperations.class)
                .limits();
            assertEquals(1, baseline.toolchainCacheMinutes());
            assertEquals(168, baseline.toolchainOfflineHours());
            assertEquals(25000L, baseline.warningPollMs());
            assertEquals(12000L, baseline.webhookPollMs());
        }
    }

    @Test
    void inheritedFieldsAndOldOverridesRespectReducedDeploymentAccess() {
        OperationsPolicy old = new OperationsPolicy(null,
            0,
            true,
            true,
            8192L,
            4096L,
            null,
            null);
        OperationsPolicy limits = new OperationsPolicy(20,
            24,
            false,
            false,
            4096L,
            2048L,
            15000L,
            30000L);
        assertFalse(old.permitted(limits, OperationsPolicy.INHERIT));
        assertTrue(old.permitted(limits, old));
        assertEquals(new OperationsPolicy(20,
                0,
                false,
                false,
                4096L,
                2048L,
                15000L,
                30000L),
            old.effective(limits));
        assertEquals(limits, OperationsPolicy.INHERIT.effective(limits));
    }
}
