package com.example.agent.common;

public record Result<T>(boolean success, String code, String message, T data) {
    public static <T> Result<T> ok(T data) {
        return new Result<>(true, "OK", "成功", data);
    }

    public static <T> Result<T> error(String code, String message) {
        return new Result<>(false, code, message, null);
    }

    public static <T> Result<T> error(String code, String message, T data) {
        return new Result<>(false, code, message, data);
    }
}
