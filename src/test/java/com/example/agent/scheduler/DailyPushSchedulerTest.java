package com.example.agent.scheduler;

import com.example.agent.config.PushProperties;
import com.example.agent.dto.BatchStatus;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.service.PushService;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DailyPushSchedulerTest {
    @Test
    void disabledScheduleDoesNotRunAndEnabledScheduleUsesSharedPushService() throws Exception {
        PushProperties properties = new PushProperties();
        PushService pushes = mock(PushService.class);
        DailyPushScheduler scheduler = new DailyPushScheduler(properties, pushes);
        scheduler.dailyPush();
        verifyNoInteractions(pushes);
        when(pushes.pushOnce()).thenReturn(PushBatchResult.of(BatchStatus.COMPLETED, "NO_USERS", "无用户",
                LocalDate.of(2026, 10, 23), List.of()));
        properties.setEnabled(true);
        scheduler.dailyPush();
        verify(pushes).pushOnce();
        Scheduled annotation = DailyPushScheduler.class.getMethod("dailyPush").getAnnotation(Scheduled.class);
        assertEquals("${push.cron}", annotation.cron());
        assertEquals("${push.zone}", annotation.zone());
    }
}
