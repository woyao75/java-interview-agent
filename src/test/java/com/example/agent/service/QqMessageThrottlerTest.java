package com.example.agent.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QqMessageThrottlerTest {
    @Test
    void everyAttemptIsAtLeastConfiguredIntervalApartWithoutRealSleep() throws Exception {
        AtomicLong nanos = new AtomicLong();
        List<Long> waits = new ArrayList<>();
        QqMessageThrottler throttler = new QqMessageThrottler(Duration.ofMillis(2100), nanos::get, delay -> {
            waits.add(delay);
            nanos.addAndGet(delay);
        });
        List<Long> attempts = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            throttler.awaitPermit();
            attempts.add(nanos.get());
        }
        assertEquals(List.of(0L, 2_100_000_000L, 4_200_000_000L, 6_300_000_000L), attempts);
        assertEquals(List.of(2_100_000_000L, 2_100_000_000L, 2_100_000_000L), waits);
    }

    @Test
    void alreadyElapsedTimeNeedsNoAdditionalWait() throws Exception {
        AtomicLong nanos = new AtomicLong();
        QqMessageThrottler throttler = new QqMessageThrottler(Duration.ofMillis(2100), nanos::get,
                delay -> fail("不应额外等待"));
        throttler.awaitPermit();
        nanos.addAndGet(3_000_000_000L);
        throttler.awaitPermit();
        assertEquals(3_000_000_000L, nanos.get());
    }

    @Test
    void interruptedWaitDoesNotProduceAnotherPermit() throws Exception {
        AtomicLong nanos = new AtomicLong();
        QqMessageThrottler throttler = new QqMessageThrottler(Duration.ofMillis(2100), nanos::get,
                delay -> { throw new InterruptedException("test"); });
        throttler.awaitPermit();
        assertThrows(InterruptedException.class, throttler::awaitPermit);
        assertEquals(0L, nanos.get());
    }
}
