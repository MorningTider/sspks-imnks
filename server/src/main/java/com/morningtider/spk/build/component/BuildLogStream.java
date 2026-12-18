package com.morningtider.spk.build.component;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 向正在查看任务的工作台发送已通过租约校验的日志增量。
 * 每次订阅限时一分钟。慢连接只保留最后一份快照，不阻塞 Worker 续租。
 */
@Component
public class BuildLogStream {

    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final ExecutorService writers = Executors.newFixedThreadPool(2);

    /**
     * 注册一个只接收指定任务输出的连接。
     *
     * @param id 任务编号
     * @return 事件流
     */
    public SseEmitter subscribe(String id) {
        SseEmitter emitter = new SseEmitter(60000L);
        Client client = new Client(id, emitter);
        emitter.onCompletion(() -> clients.remove(client));
        emitter.onError(error -> clients.remove(client));
        emitter.onTimeout(() -> {
            clients.remove(client);
            emitter.complete();
        });
        clients.add(client);
        return emitter;
    }

    /**
     * 仅在已提交的心跳或任务结束后通知订阅者。
     *
     * @param id 任务编号
     * @param phase 当前阶段，结束时为空
     * @param tail 最新有界日志尾部
     * @param done 是否结束
     */
    public void publish(String id, String phase, String tail, boolean done) {
        for (Client client : clients) {
            if (client.id.equals(id)) client.offer(new Update(phase, tail, done));
        }
    }

    /** 停止发送线程。 */
    @PreDestroy
    public void close() {
        writers.shutdownNow();
    }

    private record Update(String phase, String tail, boolean done) {}

    /** append 为 false 时替换滚动窗口，避免截断后重复拼接。 */
    private record Delta(String phase,
        String text,
        boolean append,
        boolean done) {}

    private final class Client {

        private final String id;
        private final SseEmitter emitter;
        private Update pending;
        private boolean sending;
        private String previous;

        private Client(String id, SseEmitter emitter) {
            this.id = id;
            this.emitter = emitter;
        }

        private synchronized void offer(Update update) {
            if (pending != null && pending.done()) return;
            pending = update;
            if (!sending) {
                sending = true;
                writers.execute(this::send);
            }
        }

        private void send() {
            while (clients.contains(this)) {
                Update next;
                synchronized (this) {
                    next = pending;
                    pending = null;
                    if (next == null) {
                        sending = false;
                        return;
                    }
                }
                String tail = next.tail() == null ? "" : next.tail();
                boolean append = previous != null && tail.startsWith(previous);
                String text = append ? tail.substring(previous.length()) : tail;
                try {
                    emitter.send(new Delta(next.phase(), text, append, next.done()));
                    previous = tail;
                    if (next.done()) {
                        clients.remove(this);
                        emitter.complete();
                        return;
                    }
                } catch (IOException | IllegalStateException disconnected) {
                    clients.remove(this);
                    return;
                }
            }
        }
    }
}
