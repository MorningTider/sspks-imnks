package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import java.net.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ScheduledRequestsTest {

    @Test
    void scheduledChecksDoNotMultiplyNetworkRetriesOrDisableManualRetryAfterFailure() {
        GithubRequests github = new GithubRequests();
        AtomicInteger attempts = new AtomicInteger();
        UpstreamTransientException error = new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
            null);
        assertThrows(UpstreamTransientException.class, () ->
            GithubRequests.scheduled(() ->
                github.read(List.of(Proxy.NO_PROXY), route -> {
                    attempts.incrementAndGet();
                    throw error;
                })));
        assertEquals(1, attempts.get());
        assertEquals("ready",
            github.read(List.of(Proxy.NO_PROXY), route -> {
                if (attempts.incrementAndGet() == 2) throw error;
                return "ready";
            }));
        assertEquals(3, attempts.get());
    }
}
