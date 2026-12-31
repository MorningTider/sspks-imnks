package com.morningtider.spk.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.scheduling.ProjectChecks;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 慢源不阻塞其他项目，同一项目入口继续遵守领取顺序。 */
class ProjectChecksTest {

    @Test
    void slowCheckLetsIndependentProjectThrough() {
        ProjectChecks batch = new ProjectChecks();
        CountDownLatch ready = new CountDownLatch(1);
        List<Integer> ordered = new ArrayList<>();
        batch.add("slow", () -> {
            try {
                assertTrue(ready.await(3, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            ordered.add(1);
        });
        batch.add("slow", () -> ordered.add(2));
        batch.add("ready", ready::countDown);
        batch.run();
        assertEquals(List.of(1, 2), ordered);
    }
}
