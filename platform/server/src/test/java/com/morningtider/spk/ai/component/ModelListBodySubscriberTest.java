package com.morningtider.spk.ai.component;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ModelListBodySubscriberTest {

    @Test
    void cancelsResponseWhenCombinedChunksExceedLimit() {
        ModelListBodySubscriber subscriber = new ModelListBodySubscriber();
        AtomicBoolean cancelled = new AtomicBoolean();
        subscriber.onSubscribe(
            new Flow.Subscription() {
                @Override
                public void request(long count) {}

                @Override
                public void cancel() {
                    cancelled.set(true);
                }
            }
        );
        subscriber.onNext(
            List.of(ByteBuffer.allocate(ModelListBodySubscriber.MAX_BYTES))
        );
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[] { 1 })));
        assertTrue(cancelled.get());
        CompletionException failure = assertThrows(
            CompletionException.class,
            () -> subscriber.getBody().toCompletableFuture().join()
        );
        assertInstanceOf(IOException.class, failure.getCause());
    }
}
