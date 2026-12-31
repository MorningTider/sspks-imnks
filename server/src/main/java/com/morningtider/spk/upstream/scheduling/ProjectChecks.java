package com.morningtider.spk.upstream.scheduling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/** 一轮检测按项目串行，独立项目限并发，领取和完成仍用各自的数据库事务。 */
public final class ProjectChecks {

    private final Map<String, List<Runnable>> tasks = new LinkedHashMap<>();

    /** 同项目的触发入口按添加顺序检查。 */
    public void add(String project, Runnable task) {
        tasks.computeIfAbsent(project, ignored -> new ArrayList<>()).add(task);
    }

    /** 等待本轮任务完成，不在轮次之间积压后台请求。 */
    public void run() {
        if (tasks.size() <= 1) {
            tasks.values().forEach(group -> group.forEach(Runnable::run));
            return;
        }
        try (var pool = Executors.newFixedThreadPool(Math.min(tasks.size(), 4),
                Thread.ofPlatform()
                    .daemon()
                    .name("spk-project-check-", 0)
                    .factory())) {
            CompletableFuture.allOf(tasks
                    .values()
                    .stream()
                    .map(group ->
                        CompletableFuture.runAsync(() -> group.forEach(Runnable::run),
                            pool))
                    .toArray(CompletableFuture[]::new)).join();
        }
    }
}
