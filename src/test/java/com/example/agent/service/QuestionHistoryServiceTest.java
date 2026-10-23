package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.entity.PushRecord;
import com.example.agent.repository.PushRecordRepository;
import com.example.agent.util.RedisKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuestionHistoryServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T01:00:00Z");
    private final PushProperties properties = new PushProperties();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final PushRecordRepository records = mock(PushRecordRepository.class);
    private final Map<String, Map<String, Double>> data = new HashMap<>();
    private final Map<String, Duration> ttls = new HashMap<>();
    private ZSetOperations<String, String> zsets;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        zsets = mock(ZSetOperations.class);
        when(redis.opsForZSet()).thenReturn(zsets);
        when(zsets.removeRangeByScore(anyString(), anyDouble(), anyDouble())).thenAnswer(invocation -> {
            Map<String, Double> values = values(invocation.getArgument(0));
            double min = invocation.getArgument(1);
            double max = invocation.getArgument(2);
            int before = values.size();
            values.entrySet().removeIf(entry -> entry.getValue() >= min && entry.getValue() <= max);
            return (long) before - values.size();
        });
        when(zsets.range(anyString(), eq(0L), eq(-1L))).thenAnswer(invocation ->
                new HashSet<>(values(invocation.getArgument(0)).keySet()));
        when(zsets.score(anyString(), anyString())).thenAnswer(invocation ->
                values(invocation.getArgument(0)).get(invocation.getArgument(1)));
        when(zsets.add(anyString(), anyString(), anyDouble())).thenAnswer(invocation -> {
            Double old = values(invocation.getArgument(0)).put(invocation.getArgument(1),
                    invocation.getArgument(2));
            return old == null;
        });
        when(redis.expire(anyString(), any(Duration.class))).thenAnswer(invocation -> {
            ttls.put(invocation.getArgument(0), invocation.getArgument(1));
            return true;
        });
        when(records.selectRecentAccepted(anyString(), anyString(), any())).thenReturn(List.of());
    }

    @Test
    void removesExactlyExpiredMembersAndKeepsOneMillisecondInsideWindow() {
        String key = key("alice");
        long cutoff = NOW.minus(Duration.ofDays(7)).toEpochMilli();
        values(key).put("1", (double) cutoff - 1);
        values(key).put("2", (double) cutoff);
        values(key).put("3", (double) cutoff + 1);

        assertEquals(Set.of(3L), history(NOW).recentQuestionIds("alice"));
        assertEquals(Set.of("3"), values(key).keySet());
        assertTrue(history(NOW.plusMillis(1)).recentQuestionIds("alice").isEmpty());
        assertTrue(values(key).isEmpty());
    }

    @Test
    void separatesUsersAndAppIds() {
        history(NOW).recordAccepted("alice", 1L, NOW);
        assertEquals(Set.of(1L), history(NOW).recentQuestionIds("alice"));
        assertTrue(history(NOW).recentQuestionIds("bob").isEmpty());
        properties.getQq().setAppId("other-app");
        assertTrue(history(NOW).recentQuestionIds("alice").isEmpty());
        assertEquals(Set.of("1"), values(RedisKeys.questionHistory("local-mock", "alice")).keySet());
    }

    @Test
    void writesConfirmedTimestampAndEightDayIdleTtl() {
        history(NOW).recordAccepted("alice", 7L, NOW);
        assertEquals((double) NOW.toEpochMilli(), values(key("alice")).get("7"));
        assertEquals(Duration.ofDays(8), ttls.get(key("alice")));
    }

    @Test
    void repairsLostRedisHistoryFromAcceptedRecordsUsingLatestConfirmation() {
        Instant older = NOW.minus(Duration.ofDays(2));
        Instant newer = NOW.minus(Duration.ofDays(1));
        when(records.selectRecentAccepted(anyString(), eq("alice"), any()))
                .thenReturn(List.of(accepted(4L, newer), accepted(4L, older)));

        assertEquals(Set.of(4L), history(NOW).recentQuestionIds("alice"));
        assertEquals((double) newer.toEpochMilli(), values(key("alice")).get("4"));
        assertEquals(Duration.ofDays(8), ttls.get(key("alice")));
    }

    @Test
    void repairDoesNotOverwriteNewerRedisScore() {
        values(key("alice")).put("4", (double) NOW.toEpochMilli());
        when(records.selectRecentAccepted(anyString(), eq("alice"), any()))
                .thenReturn(List.of(accepted(4L, NOW.minusSeconds(60))));

        assertEquals(Set.of(4L), history(NOW).recentQuestionIds("alice"));
        assertEquals((double) NOW.toEpochMilli(), values(key("alice")).get("4"));
    }

    @Test
    void recordConfirmationAtCutoffIsNotRestored() {
        when(records.selectRecentAccepted(anyString(), anyString(), any()))
                .thenReturn(List.of(accepted(1L, NOW.minus(Duration.ofDays(7)))));

        assertTrue(history(NOW).recentQuestionIds("alice").isEmpty());
        assertTrue(values(key("alice")).isEmpty());
    }

    @Test
    void redisFailureIsObservableInsteadOfAnEmptyHistory() {
        when(zsets.range(anyString(), eq(0L), eq(-1L)))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        DependencyUnavailableException error = assertThrows(DependencyUnavailableException.class,
                () -> history(NOW).recentQuestionIds("alice"));
        assertEquals("HISTORY_DEPENDENCY_FAILURE", error.getCode());
        assertEquals(503, error.getStatus().value());
    }

    @Test
    void recordStoreFailureStopsHistorySelection() {
        when(records.selectRecentAccepted(anyString(), anyString(), any()))
                .thenThrow(new DataAccessResourceFailureException("record store unavailable"));
        assertThrows(DependencyUnavailableException.class,
                () -> history(NOW).recentQuestionIds("alice"));
        assertTrue(values(key("alice")).isEmpty());
    }

    @Test
    void nullRedisResultIsNotInterpretedAsAnEmptyWindow() {
        when(zsets.range(anyString(), eq(0L), eq(-1L))).thenReturn(null);
        assertThrows(DependencyUnavailableException.class,
                () -> history(NOW).recentQuestionIds("alice"));
    }

    @Test
    void failedTtlWriteIsReportedAsPartialStorageFailure() {
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(false);
        DependencyUnavailableException error = assertThrows(DependencyUnavailableException.class,
                () -> history(NOW).recordAccepted("alice", 8L, NOW));
        assertEquals("HISTORY_WRITE_FAILURE", error.getCode());
        assertEquals((double) NOW.toEpochMilli(), values(key("alice")).get("8"));
    }

    private QuestionHistoryService history(Instant instant) {
        return new QuestionHistoryService(redis, records, properties, Clock.fixed(instant, ZoneOffset.UTC));
    }

    private String key(String user) {
        return RedisKeys.questionHistory(properties.getQq().getAppId(), user);
    }

    private Map<String, Double> values(String key) {
        return data.computeIfAbsent(key, ignored -> new HashMap<>());
    }

    private PushRecord accepted(long id, Instant instant) {
        PushRecord record = new PushRecord();
        record.setQuestionId(id);
        record.setUpdatedAt(LocalDateTime.ofInstant(instant, properties.zoneId()));
        return record;
    }
}
