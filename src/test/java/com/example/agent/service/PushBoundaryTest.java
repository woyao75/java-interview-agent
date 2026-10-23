package com.example.agent.service;

import com.example.agent.config.PushProperties;
import com.example.agent.dto.DeliveryStatus;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.dto.PushOutcome;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.example.agent.entity.PushRecord;
import com.example.agent.entity.Question;
import com.example.agent.mapper.PushRecordMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PushBoundaryTest {
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-22T15:59:59Z"));
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return now.get(); }
    };
    private final KnownUserService users = mock(KnownUserService.class);
    private final QuestionService questions = mock(QuestionService.class);
    private final LlmService llm = mock(LlmService.class);
    private final QqSender sender = mock(QqSender.class);
    private final PushRecordMapper mapper = mock(PushRecordMapper.class);
    private final QuestionHistoryService history = mock(QuestionHistoryService.class);

    @ParameterizedTest
    @EnumSource(value = DeliveryStatus.class, names = {"ACCEPTED", "SENDING", "UNKNOWN"})
    void crossingMidnightRechecksNewDateBeforeSending(DeliveryStatus status) {
        PushService service = service();
        PushRecord blocker = new PushRecord();
        blocker.setId(10L);
        blocker.setQuestionId(2L);
        blocker.setDeliveryStatus(status);
        when(mapper.selectDailyBlocker("local-mock", "alice", LocalDate.of(2026, 10, 23)))
                .thenReturn(blocker);
        PushBatchResult batch = service.pushOnce();
        assertEquals(1, batch.skippedCount());
        assertEquals(switch (status) {
            case ACCEPTED -> PushOutcome.SKIPPED_ALREADY_ACCEPTED;
            case SENDING -> PushOutcome.SKIPPED_SENDING;
            case UNKNOWN -> PushOutcome.SKIPPED_UNKNOWN;
            default -> throw new IllegalStateException();
        }, batch.users().get(0).status());
        verify(mapper, never()).insert(any(PushRecord.class));
        verifyNoInteractions(sender, history);
    }

    @Test
    void crossingMidnightPersistsActualAttemptDateWhenNewDateHasNoBlocker() {
        PushService service = service();
        when(mapper.insert(any(PushRecord.class))).thenAnswer(call -> {
            PushRecord record = call.getArgument(0);
            assertEquals(LocalDate.of(2026, 10, 23), record.getBizDate());
            assertEquals(DeliveryStatus.SENDING, record.getDeliveryStatus());
            record.setId(11L);
            return 1;
        });
        when(mapper.updateById(any(PushRecord.class))).thenReturn(1);
        when(sender.sendText("alice", "原题？"))
                .thenReturn(new SendResult(SendStatus.SIMULATED, null, null, "模拟", null, null));
        PushBatchResult batch = service.pushOnce();
        assertEquals(1, batch.simulatedCount());
        assertEquals(11L, batch.users().get(0).recordId());
        verify(mapper).selectDailyBlocker("local-mock", "alice", LocalDate.of(2026, 10, 22));
        verify(mapper).selectDailyBlocker("local-mock", "alice", LocalDate.of(2026, 10, 23));
        verifyNoInteractions(history);
    }

    private PushService service() {
        PushProperties properties = new PushProperties();
        when(users.listUsers()).thenReturn(List.of("alice"));
        Question question = new Question();
        question.setId(1L);
        question.setCategory("JVM");
        question.setContent("原题？");
        when(questions.selectForUser("alice")).thenReturn(Optional.of(question));
        when(llm.polish("JVM", "原题？")).thenAnswer(call -> {
            now.set(Instant.parse("2026-10-22T16:00:01Z"));
            return "原题？";
        });
        return new PushService(users, questions, llm, sender,
                new PushRecordService(mapper, properties), history, properties, clock);
    }
}
