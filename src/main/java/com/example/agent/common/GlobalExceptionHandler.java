package com.example.agent.common;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@RestControllerAdvice(basePackages = "com.example.agent.controller.debug")
public class GlobalExceptionHandler {
    // 只覆盖调试 Controller；Webhook 的握手、ACK 和错误状态自行遵循 QQ 协议。
    @ExceptionHandler(AppException.class)
    public ResponseEntity<Result<Void>> handleApplication(AppException ex) {
        log.warn("应用请求失败 httpStatus={} code={}", ex.getStatus().value(), ex.getCode());
        return ResponseEntity.status(ex.getStatus()).body(Result.error(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class,
            HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Result<Void>> handleBadRequest(Exception ex) {
        log.warn("请求参数不合法 type={}", ex.getClass().getSimpleName());
        return ResponseEntity.badRequest().body(Result.error("BAD_REQUEST", "请求参数不合法"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> handleHttpStatus(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .body(Result.error("HTTP_ERROR", "请求无法处理"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception ex) {
        // 不回传底层异常消息，避免泄露 SQL、外部响应或连接参数。
        log.error("未处理的应用异常 type={}", ex.getClass().getName());
        return ResponseEntity.internalServerError().body(Result.error("INTERNAL_ERROR", "服务内部错误"));
    }
}
