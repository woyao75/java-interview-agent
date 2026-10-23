package com.example.agent.common;

import lombok.Getter;

@Getter
public class QqTokenException extends DependencyUnavailableException {
    private final Integer httpStatus;
    private final String platformCode;
    private final String traceId;

    public QqTokenException(String reason, Integer httpStatus, String platformCode,
                            String traceId, Throwable cause) {
        super(reason, "QQ Token 获取失败，停止本轮真实发送", cause);
        this.httpStatus = httpStatus;
        this.platformCode = platformCode;
        this.traceId = traceId;
    }
}
