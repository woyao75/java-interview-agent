package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.common.QqTokenException;
import com.example.agent.config.HttpClientConfiguration;
import com.example.agent.config.PushProperties;
import com.example.agent.util.RedisKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class QqTokenServiceTest {
    private final PushProperties properties = new PushProperties();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final AtomicReference<String> cache = new AtomicReference<>();
    private final AtomicReference<Duration> ttl = new AtomicReference<>();
    private ValueOperations<String, String> values;
    private MockRestServiceServer server;
    private QqTokenService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties.getQq().setClientSecret("test-client-secret");
        properties.getQq().setTokenUrl("https://qq.example/token");
        RestTemplate client = new HttpClientConfiguration().qqRestTemplate(new RestTemplateBuilder(), properties);
        server = MockRestServiceServer.bindTo(client).build();
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(invocation -> cache.get());
        doAnswer(invocation -> {
            cache.set(invocation.getArgument(1));
            ttl.set(invocation.getArgument(2));
            return null;
        }).when(values).set(anyString(), anyString(), any(Duration.class));
        service = new QqTokenService(client, redis, new ObjectMapper(), properties);
    }

    @ParameterizedTest
    @ValueSource(strings = {"7200", "\"7200\""})
    void acceptsNumericAndStringExpiryAndSubtractsSixtySeconds(String expiry) {
        server.expect(requestTo("https://qq.example/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"appId\":\"local-mock\",\"clientSecret\":\"test-client-secret\"}"))
                .andRespond(withSuccess("{\"access_token\":\"token-a\",\"expires_in\":" + expiry + "}",
                        MediaType.APPLICATION_JSON));

        assertEquals("token-a", service.getAccessToken());
        assertEquals(Duration.ofSeconds(7140), ttl.get());
        assertEquals("token-a", service.getAccessToken());
        server.verify();
    }

    @Test
    void nonZeroBusinessCodeWithHttp200IsFailureEvenWithToken() {
        server.expect(requestTo("https://qq.example/token")).andRespond(withSuccess(
                "{\"code\":100016,\"message\":\"invalid credentials\",\"access_token\":\"bad\",\"expires_in\":7200}",
                MediaType.APPLICATION_JSON));

        QqTokenException error = assertThrows(QqTokenException.class, service::getAccessToken);
        assertEquals("100016", error.getPlatformCode());
        assertEquals(200, error.getHttpStatus());
        assertNull(cache.get());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "59", "60", "-1", "null", "\"abc\"", "1.5", "9223372036854775807"})
    void invalidOrNonPositiveCacheTtlIsNeverWritten(String expiry) {
        server.expect(requestTo("https://qq.example/token")).andRespond(withSuccess(
                "{\"access_token\":\"token-a\",\"expires_in\":" + expiry + "}", MediaType.APPLICATION_JSON));

        assertThrows(QqTokenException.class, service::getAccessToken);
        assertNull(cache.get());
        assertNull(ttl.get());
        server.verify();
    }

    @Test
    void emptyTokenIsRejected() {
        server.expect(requestTo("https://qq.example/token")).andRespond(withSuccess(
                "{\"access_token\":\" \",\"expires_in\":7200}", MediaType.APPLICATION_JSON));
        assertEquals("TOKEN_EMPTY", assertThrows(QqTokenException.class, service::getAccessToken).getCode());
        assertNull(cache.get());
        server.verify();
    }

    @Test
    void parsesHttpExceptionBodyAndPrefersTraceHeader() {
        server.expect(requestTo("https://qq.example/token")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .header("X-Tps-trace-ID", "header-trace").contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":100007,\"message\":\"invalid app\",\"trace_id\":\"body-trace\"}"));
        QqTokenException error = assertThrows(QqTokenException.class, service::getAccessToken);
        assertEquals(400, error.getHttpStatus());
        assertEquals("100007", error.getPlatformCode());
        assertEquals("header-trace", error.getTraceId());
        server.verify();
    }

    @Test
    void takesTraceFromBodyWhenHeaderMissing() {
        server.expect(requestTo("https://qq.example/token")).andRespond(withSuccess(
                "{\"code\":100007,\"trace_id\":\"body-trace\"}", MediaType.APPLICATION_JSON));
        assertEquals("body-trace", assertThrows(QqTokenException.class, service::getAccessToken).getTraceId());
        server.verify();
    }

    @Test
    void concurrentMissesUseOneRefreshAndCacheRecheck() throws Exception {
        server.expect(requestTo("https://qq.example/token")).andRespond(withSuccess(
                "{\"access_token\":\"shared-token\",\"expires_in\":7200}", MediaType.APPLICATION_JSON));
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Callable<String>> calls = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                calls.add(service::getAccessToken);
            }
            for (Future<String> result : executor.invokeAll(calls)) {
                assertEquals("shared-token", result.get());
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(Duration.ofSeconds(7140), ttl.get());
        server.verify();
    }

    @Test
    void redisFailureDoesNotBypassCacheAndRequestToken() {
        when(values.get(anyString())).thenThrow(new DataAccessResourceFailureException("redis down"));
        assertThrows(DependencyUnavailableException.class, service::getAccessToken);
        server.verify();
    }

    @Test
    void invalidationDeletesOnlyCurrentAppNamespace() {
        when(redis.delete(RedisKeys.accessToken("local-mock"))).thenReturn(true);
        service.invalidate();
        verify(redis).delete("qq:access_token:local-mock");
        server.verify();
    }
}
