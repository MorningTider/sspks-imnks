package com.morningtider.spk.ai.component;

import java.io.IOException;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * 限制模型列表的响应大小，超限时取消网络读取。
 */
public final class ModelListBodySubscriber implements BodySubscriber<byte[]> {

    public static final int MAX_BYTES = 1024 * 1024;

    private final BodySubscriber<byte[]> delegate =
        BodySubscribers.ofByteArray();
    private Flow.Subscription subscription;
    private long bytesRead;
    private boolean exceeded;

    @Override
    public CompletionStage<byte[]> getBody() {
        return delegate.getBody();
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        delegate.onSubscribe(subscription);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
        if (exceeded) {
            return;
        }
        for (ByteBuffer buffer : buffers) {
            bytesRead += buffer.remaining();
            if (bytesRead > MAX_BYTES) {
                exceeded = true;
                subscription.cancel();
                delegate.onError(
                    new IOException(
                        "AI model list response exceeded its size limit"
                    )
                );
                return;
            }
        }
        delegate.onNext(buffers);
    }

    @Override
    public void onError(Throwable error) {
        if (!exceeded) {
            delegate.onError(error);
        }
    }

    @Override
    public void onComplete() {
        if (!exceeded) {
            delegate.onComplete();
        }
    }
}
