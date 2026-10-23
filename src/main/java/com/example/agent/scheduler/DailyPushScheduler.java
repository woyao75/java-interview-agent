package com.example.agent.scheduler;

import com.example.agent.config.PushProperties;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.service.PushService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class DailyPushScheduler {
    private final PushProperties properties;
    private final PushService pushes;

    public DailyPushScheduler(PushProperties properties, PushService pushes) {
        this.properties = properties;
        this.pushes = pushes;
    }

    @Scheduled(cron = "${push.cron}", zone = "${push.zone}")
    public void dailyPush() {
        if (!properties.isEnabled()) {
            return;
        }
        PushBatchResult result = pushes.pushOnce();
        log.info("定时推送 status={} accepted={} failed={} unknown={} simulated={} skipped={} partial={}",
                result.status(), result.acceptedCount(), result.failedCount(), result.unknownCount(),
                result.simulatedCount(), result.skippedCount(), result.partialFailureCount());
    }
}
