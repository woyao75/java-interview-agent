package com.example.agent.dto;

import java.util.Objects;

public record UserPushResult(
        String userOpenid,
        Long questionId,
        Long recordId,
        PushOutcome status,
        String reasonCode,
        String message,
        SendResult sendResult,
        boolean partialFailure) {

    public UserPushResult {
        Objects.requireNonNull(status, "用户推送结果不能为空");
    }
}
