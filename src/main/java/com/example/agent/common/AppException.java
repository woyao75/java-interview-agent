package com.example.agent.common;

import java.util.Objects;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class AppException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public AppException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public AppException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = Objects.requireNonNull(status);
        this.code = Objects.requireNonNull(code);
        if (!status.isError()) {
            throw new IllegalArgumentException("应用异常必须使用 4xx 或 5xx 状态");
        }
    }
}
