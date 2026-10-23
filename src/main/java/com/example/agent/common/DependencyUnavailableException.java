package com.example.agent.common;

import org.springframework.http.HttpStatus;

public class DependencyUnavailableException extends AppException {
    public DependencyUnavailableException(String code, String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, code, message, cause);
    }
}
