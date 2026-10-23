package com.example.agent.service;

import com.example.agent.config.PushProperties;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.example.agent.util.QqDiagnostics;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "push.qq", name = "mode", havingValue = "real")
public class RealQqSender implements QqSender {
    private final RestTemplate client;
    private final QqTokenService tokens;
    private final QqMessageThrottler throttler;
    private final ObjectReader responseReader;
    private final PushProperties.Qq qq;

    public RealQqSender(@Qualifier("qqRestTemplate") RestTemplate client, QqTokenService tokens,
                        QqMessageThrottler throttler, ObjectMapper mapper, PushProperties properties) {
        this.client = client;
        this.tokens = tokens;
        this.throttler = throttler;
        // 重复字段和尾随 JSON 不能覆盖错误码后被误判为成功。
        this.responseReader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.qq = properties.getQq();
    }

    @Override
    public SendResult sendText(String userOpenid, String content) {
        if (userOpenid == null || userOpenid.isBlank() || content == null || content.isBlank()) {
            return report(userOpenid, new SendResult(SendStatus.FAILED, null, null,
                    "发送参数为空，未调用 QQ", null, null));
        }
        String token = tokens.getAccessToken();
        SendResult result = attempt(userOpenid, content, token);
        // 官方 API 指南定义 401 为认证失败、11243 为 Token 校验未通过。
        // 只对这个明确的未授权组合刷新一次；业务拒收、429、5xx 和超时绝不重发。
        if (Integer.valueOf(401).equals(result.httpStatus()) && "11243".equals(result.platformCode())) {
            report(userOpenid, result);
            tokens.invalidate();
            token = tokens.getAccessToken();
            result = attempt(userOpenid, content, token);
        }
        return report(userOpenid, result);
    }

    private SendResult attempt(String userOpenid, String content, String token) {
        try {
            throttler.awaitPermit();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new SendResult(SendStatus.FAILED, null, null, "发送等待被中断，未调用 QQ", null, null);
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "QQBot " + token);
        headers.setContentType(new MediaType("application", "json", StandardCharsets.UTF_8));
        String url = qq.getApiBaseUrl().replaceAll("/+$", "") + "/v2/users/{user_openid}/messages";
        try {
            ResponseEntity<String> response = client.exchange(url, HttpMethod.POST,
                    new HttpEntity<>(Map.of("content", content, "msg_type", 0), headers),
                    String.class, Map.of("user_openid", userOpenid));
            return interpret(response.getStatusCode().value(), response.getHeaders(), response.getBody(), token);
        } catch (RestClientResponseException ex) {
            // RestTemplate 的默认错误处理器抛出 4xx/5xx；仍须解析异常中的头和正文。
            return interpret(ex.getStatusCode().value(), ex.getResponseHeaders(), ex.getResponseBodyAsString(), token);
        } catch (ResourceAccessException ex) {
            return new SendResult(SendStatus.UNKNOWN, null, null,
                    "网络异常或超时，无法确认 QQ 是否已收到；禁止盲目重发", null, null);
        } catch (RestClientException ex) {
            return new SendResult(SendStatus.UNKNOWN, null, null,
                    "QQ 调用结果无法确认，需人工核对", null, null);
        }
    }

    private SendResult interpret(int status, HttpHeaders headers, String responseBody, String token) {
        JsonNode body = null;
        try {
            if (responseBody != null && !responseBody.isBlank()) {
                body = responseReader.readTree(responseBody);
            }
        } catch (Exception ex) {
            // 正文损坏不等于请求未执行；下面按 HTTP 状态保守分类。
            body = null;
        }
        String rawCode = scalar(body, "err_code");
        if (rawCode == null) {
            rawCode = scalar(body, "code");
        }
        String trace = headers == null ? null : headers.getFirst("X-Tps-trace-ID");
        if (trace == null || trace.isBlank()) {
            trace = scalar(body, "trace_id");
        }
        String code = safe(rawCode, token);
        trace = safe(trace, token);
        String message = safe(scalar(body, "message"), token);
        if (status >= 400 && status < 500) {
            return result(SendStatus.FAILED, status, code, message, "QQ 明确拒绝请求", trace, null);
        }
        if (status != 200) {
            return result(SendStatus.UNKNOWN, status, code, message,
                    "非普通成功状态，提交结果待核对", trace, null);
        }
        if (body == null || !body.isObject()) {
            return result(SendStatus.UNKNOWN, status, code, null, "QQ 成功响应结构不完整", trace, null);
        }
        boolean invalidError = false;
        for (String field : new String[]{"err_code", "code"}) {
            if (body.has(field)) {
                String value = scalar(body, field);
                if (value != null && value.matches("-?[0-9]+") && !value.matches("-?0+")) {
                    return result(SendStatus.FAILED, status, safe(value, token), message,
                            "QQ 业务拒绝请求", trace, null);
                }
                if (value == null || !value.matches("-?0+")) {
                    invalidError = true;
                }
            }
        }
        if (invalidError) {
            return result(SendStatus.UNKNOWN, status, code, null, "QQ 错误字段格式异常", trace, null);
        }
        String messageId = text(body, "id");
        String timestamp = text(body, "timestamp");
        if (messageId == null || messageId.isBlank() || timestamp == null || timestamp.isBlank()) {
            return result(SendStatus.UNKNOWN, status, code, null, "QQ 未返回完整消息 ID 和时间戳", trace, null);
        }
        try {
            OffsetDateTime.parse(timestamp);
        } catch (DateTimeParseException ex) {
            return result(SendStatus.UNKNOWN, status, code, null, "QQ 消息时间戳格式异常", trace, null);
        }
        return result(SendStatus.ACCEPTED, status, code, null, "QQ 已接受，不代表用户已读", trace, messageId);
    }

    private String scalar(JsonNode body, String field) {
        JsonNode value = body == null ? null : body.get(field);
        return value != null && (value.isTextual() || value.isNumber()) ? value.asText() : null;
    }

    private String text(JsonNode body, String field) {
        JsonNode value = body == null ? null : body.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private String safe(String value, String token) {
        return QqDiagnostics.safe(value, token, qq.getClientSecret(), qq.getBotSecret());
    }

    private SendResult result(SendStatus status, int http, String code, String message,
                              String fallback, String trace, String messageId) {
        return new SendResult(status, http, code,
                message == null || message.isBlank() ? fallback : message, trace, messageId);
    }

    private SendResult report(String user, SendResult result) {
        if (result.status() == SendStatus.FAILED || result.status() == SendStatus.UNKNOWN) {
            log.error("QQ 发送结果 status={} httpStatus={} platformCode={} message={} traceId={} user={}",
                    result.status(), result.httpStatus(), result.platformCode(), result.message(),
                    result.traceId(), QqDiagnostics.maskedUser(user));
        } else {
            log.info("QQ 已接受 user={} traceId={}", QqDiagnostics.maskedUser(user), result.traceId());
        }
        return result;
    }
}
