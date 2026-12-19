package com.flashbuy.config;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 独立确认计时器；不暴露 ScheduledExecutorService Bean，避免被 Spring 用作后台任务调度器。 */
public class SeckillPublisherTimeouts implements AutoCloseable {
    private final ScheduledThreadPoolExecutor executor;

    public SeckillPublisherTimeouts() {
        executor = new ScheduledThreadPoolExecutor(2, runnable -> {
            Thread thread = new Thread(runnable, "seckill-publisher-timeout");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
        return executor.schedule(task, delay, unit);
    }

    @Override
    public void close() {
        executor.shutdown();
    }
}
