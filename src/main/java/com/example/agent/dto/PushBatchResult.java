package com.example.agent.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

public record PushBatchResult(
        BatchStatus status,
        String reasonCode,
        String message,
        LocalDate bizDate,
        List<UserPushResult> users,
        long acceptedCount,
        long failedCount,
        long unknownCount,
        long simulatedCount,
        long skippedCount,
        long partialFailureCount) {

    public PushBatchResult {
        Objects.requireNonNull(status, "批次状态不能为空");
        users = List.copyOf(users);
    }

    public static PushBatchResult of(BatchStatus status, String reasonCode, String message,
                                     LocalDate bizDate, List<UserPushResult> users) {
        List<UserPushResult> snapshot = List.copyOf(users);
        return new PushBatchResult(status, reasonCode, message, bizDate, snapshot,
                count(snapshot, PushOutcome.ACCEPTED),
                count(snapshot, PushOutcome.FAILED),
                count(snapshot, PushOutcome.UNKNOWN),
                count(snapshot, PushOutcome.SIMULATED),
                snapshot.stream().filter(user -> user.status().isSkipped()).count(),
                snapshot.stream().filter(UserPushResult::partialFailure).count());
    }

    private static long count(List<UserPushResult> users, PushOutcome status) {
        return users.stream().filter(user -> user.status() == status).count();
    }
}
