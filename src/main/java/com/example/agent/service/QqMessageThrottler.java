package com.example.agent.service;

import com.example.agent.config.PushProperties;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class QqMessageThrottler {
    private final long intervalNanos;
    private final LongSupplier nanoTime;
    private final Sleeper sleeper;
    private boolean attempted;
    private long lastAttempt;

    @Autowired
    public QqMessageThrottler(PushProperties properties) {
        this(properties.getQq().getMinMessageInterval(), System::nanoTime,
                nanos -> Thread.sleep(nanos / 1_000_000L, (int) (nanos % 1_000_000L)));
    }

    QqMessageThrottler(Duration interval, LongSupplier nanoTime, Sleeper sleeper) {
        this.intervalNanos = interval.toNanos();
        this.nanoTime = nanoTime;
        this.sleeper = sleeper;
    }

    // 一个 Bot 共用一个实例；所有真实消息尝试（含鉴权重试）均从此处通过。
    public synchronized void awaitPermit() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("发送线程已被中断");
        }
        if (attempted) {
            long remaining;
            while ((remaining = intervalNanos - (nanoTime.getAsLong() - lastAttempt)) > 0) {
                sleeper.sleep(remaining);
            }
        }
        lastAttempt = nanoTime.getAsLong();
        attempted = true;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long nanos) throws InterruptedException;
    }
}
