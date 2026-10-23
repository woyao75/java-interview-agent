package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.common.QqTokenException;
import com.example.agent.config.PushProperties;
import com.example.agent.util.QqDiagnostics;
import com.example.agent.util.RedisKeys;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "push.qq", name = "mode", havingValue = "real")
public class QqTokenService {
    private final RestTemplate client;
    private final StringRedisTemplate redis;
    private final ObjectReader responseReader;
    private final PushProperties.Qq qq;
    private final ReentrantLock refreshLock = new ReentrantLock();

    public QqTokenService(@Qualifier("qqRestTemplate") RestTemplate client, StringRedisTemplate redis,
                           ObjectMapper mapper, PushProperties properties) {
        this.client = client;
        this.redis = redis;
        this.responseReader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.qq = properties.getQq();
    }

    public String getAccessToken() {
        String cached = readCache();
        if (cached != null && !cached.isBlank()) {
            return cached;
        }
        refreshLock.lock();
        try {
            cached = readCache();
            if (cached != null && !cached.isBlank()) {
                return cached;
            }
            return fetchAndCache();
        } finally {
            refreshLock.unlock();
        }
    }

    public void invalidate() {
        try {
            Boolean removed = redis.delete(RedisKeys.accessToken(qq.getAppId()));
            if (removed == null) {
                throw new IllegalStateException("Token 缓存删除未返回结果");
            }
        } catch (RuntimeException ex) {
            throw new DependencyUnavailableException("TOKEN_CACHE_FAILURE", "Token 缓存失效处理失败", ex);
        }
    }

    private String readCache() {
        try {
            return redis.opsForValue().get(RedisKeys.accessToken(qq.getAppId()));
        } catch (RuntimeException ex) {
            throw new DependencyUnavailableException("TOKEN_CACHE_FAILURE", "Token 缓存不可用", ex);
        }
    }

    private String fetchAndCache() {
        if (qq.getClientSecret() == null || qq.getClientSecret().isBlank()) {
            throw failure("TOKEN_CREDENTIAL_MISSING", null, null, null, "缺少 ClientSecret");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response;
        try {
            response = client.exchange(qq.getTokenUrl(), HttpMethod.POST, new HttpEntity<>(
                    Map.of("appId", qq.getAppId(), "clientSecret", qq.getClientSecret()), headers), String.class);
        } catch (RestClientResponseException ex) {
            JsonNode body = parse(ex.getResponseBodyAsString());
            throw failure("TOKEN_HTTP_ERROR", ex.getStatusCode().value(), code(body),
                    trace(ex.getResponseHeaders(), body), "Token 接口 HTTP 错误");
        } catch (RestClientException ex) {
            // 请求地址和异常消息可能包含敏感信息，不记录原异常文本。
            throw failure("TOKEN_NETWORK_ERROR", null, null, null, "Token 网络请求失败");
        }
        JsonNode body = parse(response.getBody());
        Integer status = response.getStatusCode().value();
        String traceId = trace(response.getHeaders(), body);
        if (status != 200 || body == null || !body.isObject()) {
            throw failure("TOKEN_RESPONSE_INVALID", status, code(body), traceId, "Token 响应无效");
        }
        String code = code(body);
        if (body.has("code") && !"0".equals(code)) {
            throw failure("TOKEN_BUSINESS_ERROR", status, code, traceId, "Token 接口返回业务错误");
        }
        String token = text(body, "access_token");
        long expiresIn;
        try {
            JsonNode expiry = body.path("expires_in");
            if (!expiry.isIntegralNumber() && !expiry.isTextual()) {
                throw new IllegalArgumentException("有效期不是整数");
            }
            String raw = expiry.asText();
            if (!raw.matches("[0-9]+")) {
                throw new IllegalArgumentException("有效期格式不合法");
            }
            expiresIn = Long.parseLong(raw);
            // Redis 毫秒 TTL 也须能表示，不能通过溢出改变凭证有效期。
            Duration.ofSeconds(expiresIn).toMillis();
        } catch (RuntimeException ex) {
            throw failure("TOKEN_EXPIRY_INVALID", status, code, traceId, "Token expires_in 不合法");
        }
        if (token == null || token.isBlank()) {
            throw failure("TOKEN_EMPTY", status, code, traceId, "Token 为空");
        }
        long margin = qq.getTokenSafetyMargin().toSeconds();
        if (expiresIn <= margin) {
            throw failure("TOKEN_TTL_TOO_SHORT", status, code, traceId, "Token 有效期不足安全余量");
        }
        try {
            redis.opsForValue().set(RedisKeys.accessToken(qq.getAppId()), token,
                    Duration.ofSeconds(expiresIn - margin));
        } catch (RuntimeException ex) {
            throw new DependencyUnavailableException("TOKEN_CACHE_FAILURE", "Token 缓存写入失败", ex);
        }
        return token;
    }

    private JsonNode parse(String body) {
        try {
            return body == null ? null : responseReader.readTree(body);
        } catch (Exception ex) {
            return null;
        }
    }

    private String code(JsonNode body) {
        return body == null ? null : text(body, "code");
    }

    private String text(JsonNode body, String field) {
        if (body == null) {
            return null;
        }
        JsonNode value = body.path(field);
        return value.isTextual() || value.isNumber() ? value.asText() : null;
    }

    private String trace(HttpHeaders headers, JsonNode body) {
        String header = headers == null ? null : headers.getFirst("X-Tps-trace-ID");
        return safe(header == null || header.isBlank() ? text(body, "trace_id") : header);
    }

    private String safe(String value) {
        return QqDiagnostics.safe(value, qq.getClientSecret(), qq.getBotSecret());
    }

    private QqTokenException failure(String reason, Integer status, String code, String trace, String message) {
        String safeCode = safe(code);
        String safeTrace = safe(trace);
        log.error("QQ Token 失败 reason={} httpStatus={} platformCode={} message={} traceId={}",
                reason, status, safeCode, safe(message), safeTrace);
        return new QqTokenException(reason, status, safeCode, safeTrace, null);
    }
}
