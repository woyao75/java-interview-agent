package com.example.agent.dto;

import java.util.Objects;

public record SendResult(
        SendStatus status,
        Integer httpStatus,
        String platformCode,
        String message,
        String traceId,
        String messageId) {

    public SendResult {
        Objects.requireNonNull(status, "发送状态不能为空");
        if (status == SendStatus.ACCEPTED && (messageId == null || messageId.isBlank())) {
            throw new IllegalArgumentException("ACCEPTED 必须包含非空 QQ 消息 ID");
        }
    }

    public static SendResult simulated() {
        return new SendResult(SendStatus.SIMULATED, null, null, "模拟发送，未请求 QQ", null, null);
    }
}
