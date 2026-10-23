package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.BatchStatus;
import com.example.agent.dto.DeliveryStatus;
import com.example.agent.dto.GeneratedQuestion;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.dto.PushOutcome;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.example.agent.entity.PushRecord;
import com.example.agent.entity.Question;
import com.example.agent.repository.PushRecordRepository;
import com.example.agent.repository.QuestionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PushServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T16:30:00Z");
    private final PushProperties properties = new PushProperties();
    private final KnownUserService users = mock(KnownUserService.class);
    private final QuestionHistoryService history = mock(QuestionHistoryService.class);
    private final QuestionRepository questionRepository = mock(QuestionRepository.class);
    private final PushRecordRepository recordRepository = mock(PushRecordRepository.class);
    private final LlmService llm = mock(LlmService.class);
    private final QqSender sender = mock(QqSender.class);
    private final List<PushRecord> stored = new ArrayList<>();
    private PushService pushes;

    @BeforeEach
    void setUp() {
        Question question = new Question();
        question.setId(1L);
        question.setCategory("JVM");
        question.setContent("什么是 GC Roots？");
        question.setAnswer("不应出现在推送中的答案");
        question.setDifficulty(2);
        when(users.listUsers()).thenReturn(List.of("alice"));
        when(history.recentQuestionIds(anyString())).thenReturn(Set.of());
        when(llm.generate(anyList())).thenReturn(new GeneratedQuestion("JVM", 2,
                "什么是 GC Roots？", "不应出现在推送中的答案"));
        when(questionRepository.insert(any(Question.class))).thenAnswer(call -> {
            Question generated = call.getArgument(0);
            generated.setId(1L);
            return 1;
        });
        when(questionRepository.selectBatchIds(anyCollection())).thenReturn(List.of(question));
        when(sender.sendText(anyString(), anyString())).thenReturn(accepted());
        when(recordRepository.selectDailyBlocker(anyString(), anyString(), any())).thenAnswer(invocation ->
                stored.stream().filter(record -> record.getAppId().equals(invocation.getArgument(0))
                        && record.getUserOpenid().equals(invocation.getArgument(1))
                        && record.getBizDate().equals(invocation.getArgument(2))
                        && Set.of(DeliveryStatus.ACCEPTED, DeliveryStatus.SENDING, DeliveryStatus.UNKNOWN)
                        .contains(record.getDeliveryStatus())).findFirst().orElse(null));
        when(recordRepository.insert(any(PushRecord.class))).thenAnswer(invocation -> {
            PushRecord record = invocation.getArgument(0);
            record.setId((long) stored.size() + 1);
            PushRecord snapshot = new PushRecord();
            BeanUtils.copyProperties(record, snapshot);
            stored.add(snapshot);
            return 1;
        });
        when(recordRepository.updateById(any(PushRecord.class))).thenAnswer(invocation -> {
            PushRecord update = invocation.getArgument(0);
            PushRecord record = stored.stream().filter(row -> row.getId().equals(update.getId()))
                    .findFirst().orElseThrow();
            record.setDeliveryStatus(update.getDeliveryStatus());
            record.setSuccess(update.getSuccess());
            record.setErrorMsg(update.getErrorMsg());
            record.setQqMessageId(update.getQqMessageId());
            record.setTraceId(update.getTraceId());
            record.setUpdatedAt(update.getUpdatedAt());
            return 1;
        });
        pushes = new PushService(users, new QuestionService(questionRepository, history, llm, Clock.fixed(NOW, ZoneOffset.UTC), properties), sender,
                new PushRecordService(recordRepository, properties), history, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void acceptedIsPersistedAndBlocksSecondManualCallEvenWhenScheduleDisabled() {
        when(sender.sendText(anyString(), anyString())).thenAnswer(invocation -> {
            assertEquals(DeliveryStatus.SENDING, stored.get(0).getDeliveryStatus());
            assertEquals(0, stored.get(0).getSuccess());
            return accepted();
        });
        assertFalse(properties.isEnabled());
        PushBatchResult first = pushes.pushOnce();
        assertEquals(1, first.acceptedCount());
        assertEquals(LocalDate.of(2026, 10, 23), first.bizDate());
        assertEquals(DeliveryStatus.ACCEPTED, stored.get(0).getDeliveryStatus());
        assertEquals(1, stored.get(0).getSuccess());
        assertEquals("qq-1", stored.get(0).getQqMessageId());
        assertEquals(LocalDateTime.of(2026, 10, 23, 0, 30), stored.get(0).getPushTime());
        assertEquals("什么是 GC Roots？", stored.get(0).getPushContent());
        verify(history).recordAccepted("alice", 1L, NOW);

        PushBatchResult second = pushes.pushOnce();
        assertEquals(PushOutcome.SKIPPED_ALREADY_ACCEPTED, second.users().get(0).status());
        assertEquals(1, second.skippedCount());
        assertEquals(1, stored.size());
        verify(sender, times(1)).sendText(anyString(), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = DeliveryStatus.class, names = {"ACCEPTED", "SENDING", "UNKNOWN"})
    void existingDailyBlockerPreventsQuestionSelectionAndSend(DeliveryStatus status) {
        pushes.pushOnce();
        stored.get(0).setDeliveryStatus(status);
        clearInvocations(sender, questionRepository, history);

        PushBatchResult result = pushes.pushOnce();
        assertEquals(1, result.skippedCount());
        assertEquals(switch (status) {
            case ACCEPTED -> PushOutcome.SKIPPED_ALREADY_ACCEPTED;
            case SENDING -> PushOutcome.SKIPPED_SENDING;
            case UNKNOWN -> PushOutcome.SKIPPED_UNKNOWN;
            default -> throw new IllegalStateException();
        }, result.users().get(0).status());
        verifyNoInteractions(sender, questionRepository, history);
    }

    @Test
    void unknownIsNotSuccessfulAndBlocksLaterManualCalls() {
        when(sender.sendText(anyString(), anyString())).thenReturn(
                new SendResult(SendStatus.UNKNOWN, null, null, "响应丢失", null, null));
        assertEquals(1, pushes.pushOnce().unknownCount());
        assertEquals(DeliveryStatus.UNKNOWN, stored.get(0).getDeliveryStatus());
        assertEquals(0, stored.get(0).getSuccess());
        assertEquals(PushOutcome.SKIPPED_UNKNOWN, pushes.pushOnce().users().get(0).status());
        verify(sender, times(1)).sendText(anyString(), anyString());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void definiteFailureCanBeRetriedByNextManualCallAndDoesNotWriteHistory() {
        when(sender.sendText(anyString(), anyString())).thenReturn(failed(), accepted());
        assertEquals(1, pushes.pushOnce().failedCount());
        assertEquals(DeliveryStatus.FAILED, stored.get(0).getDeliveryStatus());
        assertEquals(0, stored.get(0).getSuccess());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());

        assertEquals(1, pushes.pushOnce().acceptedCount());
        assertEquals(2, stored.size());
        verify(sender, times(2)).sendText(anyString(), anyString());
        verify(history).recordAccepted("alice", 1L, NOW);
    }

    @Test
    void realMockImplementationDoesNotConsumeHistoryOrDailySuccess() {
        pushes = new PushService(users, new QuestionService(questionRepository, history, llm, Clock.fixed(NOW, ZoneOffset.UTC), properties), new MockQqSender(),
                new PushRecordService(recordRepository, properties), history, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals(1, pushes.pushOnce().simulatedCount());
        assertEquals(1, pushes.pushOnce().simulatedCount());
        assertEquals(2, stored.size());
        assertTrue(stored.stream().allMatch(record -> record.getDeliveryStatus() == DeliveryStatus.SIMULATED
                && record.getSuccess() == 0));
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
        verifyNoInteractions(sender);
    }

    @Test
    void noUsersIsAnEmptySuccessfulBatch() {
        when(users.listUsers()).thenReturn(List.of());
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.COMPLETED, result.status());
        assertEquals("NO_USERS", result.reasonCode());
        assertTrue(result.users().isEmpty());
        verifyNoInteractions(sender, history, questionRepository, recordRepository);
    }

    @Test
    void duplicateGeneratedQuestionDoesNotSendOrInsertRecordOrClearHistory() {
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(PushOutcome.SKIPPED_NO_QUESTION, result.users().get(0).status());
        assertEquals(1, result.skippedCount());
        assertTrue(stored.isEmpty());
        verifyNoInteractions(sender);
        verify(llm).generate(List.of("什么是 GC Roots？"));
        verify(questionRepository, never()).insert(any(Question.class));
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void questionArchiveFailurePreventsSendingAndStopsBatch() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(questionRepository.insert(any(Question.class))).thenThrow(new DataAccessResourceFailureException("down"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, result.status());
        assertEquals("QUESTION_ARCHIVE_FAILED", result.users().get(0).reasonCode());
        assertEquals("BATCH_STOPPED", result.users().get(1).reasonCode());
        assertTrue(stored.isEmpty());
        verifyNoInteractions(sender);
    }

    @Test
    void modelUnavailableDoesNotFallbackToLocalArchiveAndStopsBatch() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(llm.generate(anyList())).thenThrow(dependency("LLM_KEY_MISSING"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, result.status());
        assertEquals("LLM_KEY_MISSING", result.users().get(0).reasonCode());
        assertTrue(stored.isEmpty());
        verifyNoInteractions(sender, questionRepository);
    }

    @Test
    void invalidGeneratedQuestionIsVisibleAndDoesNotHideNextUsersResult() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(llm.generate(anyList())).thenThrow(new com.example.agent.common.AppException(
                org.springframework.http.HttpStatus.BAD_GATEWAY, "LLM_QUESTION_INVALID", "题目无效"))
                .thenReturn(new GeneratedQuestion("JVM", 2, "什么是 GC Roots？", "答案"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(1, result.failedCount());
        assertEquals(1, result.acceptedCount());
        assertEquals("LLM_QUESTION_INVALID", result.users().get(0).reasonCode());
        assertEquals(1, stored.size());
        verify(sender, never()).sendText(eq("alice"), anyString());
    }

    @Test
    void sendingInsertFailurePreventsAnyQqRequestAndStopsRemainingUsers() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(recordRepository.insert(any(PushRecord.class)))
                .thenThrow(new DataAccessResourceFailureException("redis down"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, result.status());
        assertEquals(2, result.skippedCount());
        assertEquals("SENDING_WRITE_FAILED", result.users().get(0).reasonCode());
        assertEquals("BATCH_STOPPED", result.users().get(1).reasonCode());
        verifyNoInteractions(sender);
    }

    @Test
    void oneRecipientRejectionDoesNotHideOtherRecipientResult() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(sender.sendText(eq("alice"), anyString())).thenReturn(failed());
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.COMPLETED, result.status());
        assertEquals(1, result.failedCount());
        assertEquals(1, result.acceptedCount());
        assertEquals(List.of(PushOutcome.FAILED, PushOutcome.ACCEPTED),
                result.users().stream().map(user -> user.status()).toList());
        verify(history, never()).recordAccepted(eq("alice"), anyLong(), any());
        verify(history).recordAccepted("bob", 1L, NOW);
    }

    @Test
    void historyDependencyFailureStopsBatchWithoutBypassingDedup() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(history.recentQuestionIds("alice")).thenThrow(dependency("HISTORY_DEPENDENCY_FAILURE"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, result.status());
        assertEquals(2, result.skippedCount());
        verifyNoInteractions(sender);
        assertTrue(stored.isEmpty());
    }

    @Test
    void acceptedButRecordUpdateFailureKeepsSendingAndNeverCompensatesByResending() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(recordRepository.updateById(any(PushRecord.class)))
                .thenThrow(new DataAccessResourceFailureException("redis down"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.PARTIAL_FAILURE, result.status());
        assertEquals(1, result.acceptedCount());
        assertEquals(1, result.partialFailureCount());
        assertEquals(1, result.skippedCount());
        assertEquals("qq-1", result.users().get(0).sendResult().messageId());
        assertEquals(DeliveryStatus.SENDING, stored.get(0).getDeliveryStatus());
        verify(history).recordAccepted("alice", 1L, NOW);
        when(users.listUsers()).thenReturn(List.of("alice"));
        assertEquals(PushOutcome.SKIPPED_SENDING, pushes.pushOnce().users().get(0).status());
        verify(sender, times(1)).sendText(anyString(), anyString());
    }

    @Test
    void acceptedButRedisWriteFailureKeepsRecordedSuccessAndStopsBatch() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        doThrow(dependency("HISTORY_WRITE_FAILURE")).when(history).recordAccepted("alice", 1L, NOW);
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.PARTIAL_FAILURE, result.status());
        assertEquals(1, result.acceptedCount());
        assertEquals(1, result.partialFailureCount());
        assertEquals(DeliveryStatus.ACCEPTED, stored.get(0).getDeliveryStatus());
        when(users.listUsers()).thenReturn(List.of("alice"));
        assertEquals(PushOutcome.SKIPPED_ALREADY_ACCEPTED, pushes.pushOnce().users().get(0).status());
        verify(sender, times(1)).sendText(anyString(), anyString());
    }

    @Test
    void senderUnexpectedExceptionIsPersistedAsUnknown() {
        when(sender.sendText(anyString(), anyString())).thenThrow(new IllegalStateException("unexpected"));
        assertEquals(1, pushes.pushOnce().unknownCount());
        assertEquals(DeliveryStatus.UNKNOWN, stored.get(0).getDeliveryStatus());
        assertEquals(PushOutcome.SKIPPED_UNKNOWN, pushes.pushOnce().users().get(0).status());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void senderDependencyFailureStopsOtherUsersAndPersistsDefiniteNonSubmission() {
        when(users.listUsers()).thenReturn(List.of("alice", "bob"));
        when(sender.sendText(anyString(), anyString())).thenThrow(dependency("TOKEN_CACHE_FAILURE"));
        PushBatchResult result = pushes.pushOnce();
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, result.status());
        assertEquals(1, result.failedCount());
        assertEquals(1, result.skippedCount());
        assertEquals(DeliveryStatus.FAILED, stored.get(0).getDeliveryStatus());
        verify(sender, times(1)).sendText(anyString(), anyString());
    }

    @Test
    void concurrentEntryReturnsBusyWithoutWaitingAndLockIsReleased() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(sender.sendText(anyString(), anyString())).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return accepted();
        });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(pushes::pushOnce);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(BatchStatus.SKIPPED_BUSY, pushes.pushOnce().status());
            release.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS).acceptedCount());
            assertEquals(BatchStatus.COMPLETED, pushes.pushOnce().status());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void dependencyFailureReleasesLockAndErrorIsNotSwallowed() {
        when(users.listUsers()).thenThrow(dependency("KNOWN_USERS_UNAVAILABLE"));
        assertEquals(BatchStatus.DEPENDENCY_FAILURE, pushes.pushOnce().status());
        doThrow(new LinkageError("test error")).when(users).listUsers();
        assertThrows(LinkageError.class, pushes::pushOnce);
        doReturn(List.of()).when(users).listUsers();
        assertEquals(BatchStatus.COMPLETED, pushes.pushOnce().status());
    }

    private SendResult accepted() {
        return new SendResult(SendStatus.ACCEPTED, 200, null, "QQ 已接受", "trace-1", "qq-1");
    }

    private SendResult failed() {
        return new SendResult(SendStatus.FAILED, 403, "40054013", "用户拒收", "trace-2", null);
    }

    private DependencyUnavailableException dependency(String code) {
        return new DependencyUnavailableException(code, "依赖不可用", null);
    }
}
