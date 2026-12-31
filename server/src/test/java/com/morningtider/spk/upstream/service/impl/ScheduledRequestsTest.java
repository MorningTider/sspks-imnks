package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScheduledRequestsTest {

    @Test
    void scheduledChecksDoNotMultiplyNetworkRetriesOrDisableManualRetryAfterFailure() {
        GithubRequests github = new GithubRequests();
        var attempts = new AtomicInteger();
        var error = new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
            null);
        assertThrows(UpstreamTransientException.class, () ->
            GithubRequests.scheduled(() ->
                github.read(() -> {
                    attempts.incrementAndGet();
                    throw error;
                })));
        assertEquals(1, attempts.get());
        assertEquals("ready",
            github.read(() -> {
                if (attempts.incrementAndGet() == 2) throw error;
                return "ready";
            }));
        assertEquals(3, attempts.get());
    }
}
