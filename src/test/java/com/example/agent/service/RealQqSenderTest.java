package com.example.agent.service;

import com.example.agent.config.HttpClientConfiguration;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class RealQqSenderTest {
    private static final String URL = "https://qq.example/v2/users/alice/messages";
    private static final String ACCEPTED = "{\"id\":\"message-1\",\"timestamp\":\"2026-10-22T09:00:00+08:00\"}";
    private final PushProperties properties = new PushProperties();
    private final QqTokenService tokens = mock(QqTokenService.class);
    private final AtomicLong nanos = new AtomicLong();
    private final List<Long> waits = new ArrayList<>();
    private MockRestServiceServer server;
    private RealQqSender sender;

    @BeforeEach
    void setUp() {
        properties.getQq().setApiBaseUrl("https://qq.example/");
        properties.getQq().setClientSecret("test-client-secret");
        properties.getQq().setBotSecret("test-bot-secret");
        RestTemplate client = new HttpClientConfiguration().qqRestTemplate(new RestTemplateBuilder(), properties);
        server = MockRestServiceServer.bindTo(client).build();
        when(tokens.getAccessToken()).thenReturn("test-token");
        QqMessageThrottler throttler = new QqMessageThrottler(Duration.ofMillis(2100), nanos::get, delay -> {
            waits.add(delay);
            nanos.addAndGet(delay);
        });
        sender = new RealQqSender(client, tokens, throttler, new ObjectMapper(), properties);
    }

    @Test
    void acceptsSuccessWithoutErrCodeAndSendsOnlyActiveTextFields() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "QQBot test-token"))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, "application/json;charset=UTF-8"))
                .andExpect(request -> {
                    JsonNode body = new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString());
                    assertEquals(2, body.size());
                    assertEquals("问题？", body.path("content").asText());
                    assertEquals(0, body.path("msg_type").asInt());
                }).andRespond(withSuccess(ACCEPTED, MediaType.APPLICATION_JSON)
                        .header("X-Tps-trace-ID", "header-trace"));

        SendResult result = sender.sendText("alice", "问题？");
        assertEquals(SendStatus.ACCEPTED, result.status());
        assertEquals("message-1", result.messageId());
        assertEquals("header-trace", result.traceId());
        assertNull(result.platformCode());
        server.verify();
    }

    @Test
    void openidIsEncodedAsOneUriTemplateVariable() {
        server.expect(requestTo("https://qq.example/v2/users/a%2Fb%20c%3Fx/messages"))
                .andRespond(withSuccess(ACCEPTED, MediaType.APPLICATION_JSON));
        assertEquals(SendStatus.ACCEPTED, sender.sendText("a/b c?x", "问题？").status());
        server.verify();
    }

    @Test
    void http200BusinessRejectionIsFailureAndTraceHeaderWins() {
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"err_code\":40054013,\"message\":\"用户拒收\",\"trace_id\":\"body-trace\"}",
                MediaType.APPLICATION_JSON).header("X-Tps-trace-ID", "header-trace"));
        SendResult result = sender.sendText("alice", "问题？");
        assertEquals(SendStatus.FAILED, result.status());
        assertEquals("40054013", result.platformCode());
        assertEquals("header-trace", result.traceId());
        assertNull(result.messageId());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @Test
    void compatibilityCodeNonZeroOverridesEvenCompleteMessageData() {
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"code\":40034105,\"id\":\"m\",\"timestamp\":\"2026-10-22T09:00:00+08:00\"}",
                MediaType.APPLICATION_JSON));
        assertEquals(SendStatus.FAILED, sender.sendText("alice", "问题？").status());
        server.verify();
    }

    @Test
    void parsesHttpExceptionBodyAndFallsBackToBodyTrace() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"err_code\":40034105,\"message\":\"无主动消息权限\",\"trace_id\":\"body-trace\"}"));
        SendResult result = sender.sendText("alice", "问题？");
        assertEquals(SendStatus.FAILED, result.status());
        assertEquals(403, result.httpStatus());
        assertEquals("40034105", result.platformCode());
        assertEquals("body-trace", result.traceId());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @Test
    void timeoutIsUnknownAndNeverRetried() {
        server.expect(requestTo(URL)).andRespond(request -> { throw new SocketTimeoutException("read timeout"); });
        SendResult result = sender.sendText("alice", "问题？");
        assertEquals(SendStatus.UNKNOWN, result.status());
        assertNull(result.httpStatus());
        assertNull(result.messageId());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 202, 204, 500, 504})
    void specialAndServerErrorStatusesAreNotOrdinarySuccess(int status) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON).body(ACCEPTED));
        assertEquals(SendStatus.UNKNOWN, sender.sendText("alice", "问题？").status());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @Test
    void rateLimitIsFailureWithoutRetry() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"err_code\":40034100,\"message\":\"频率超限\"}"));
        assertEquals(SendStatus.FAILED, sender.sendText("alice", "问题？").status());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{bad-json", "{\"err_code\":0}", "{\"id\":\"m\"}",
            "{\"id\":\"\",\"timestamp\":\"2026-10-22T09:00:00+08:00\"}",
            "{\"id\":\"m\",\"timestamp\":\"bad-time\"}",
            "{\"id\":\"m\",\"timestamp\":\"2026-10-22T09:00:00+08:00\",\"err_code\":null}"})
    void incompleteOrInvalidSuccessBodyIsUnknown(String body) {
        server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertEquals(SendStatus.UNKNOWN, sender.sendText("alice", "问题？").status());
        server.verify();
    }

    @Test
    void explicitTokenRejectionRefreshesAndRetriesOnlyOnceThroughThrottler() {
        when(tokens.getAccessToken()).thenReturn("old-token", "new-token");
        server.expect(requestTo(URL)).andExpect(header(HttpHeaders.AUTHORIZATION, "QQBot old-token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"err_code\":11243,\"message\":\"token rejected\"}"));
        server.expect(requestTo(URL)).andExpect(header(HttpHeaders.AUTHORIZATION, "QQBot new-token"))
                .andRespond(withSuccess(ACCEPTED, MediaType.APPLICATION_JSON));

        assertEquals(SendStatus.ACCEPTED, sender.sendText("alice", "问题？").status());
        assertEquals(List.of(2_100_000_000L), waits);
        verify(tokens).invalidate();
        verify(tokens, times(2)).getAccessToken();
        server.verify();
    }

    @Test
    void secondAuthenticationFailureIsNotRetriedAgain() {
        for (int index = 0; index < 2; index++) {
            server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON).body("{\"err_code\":11243}"));
        }
        assertEquals(SendStatus.FAILED, sender.sendText("alice", "问题？").status());
        verify(tokens).invalidate();
        assertEquals(1, waits.size());
        server.verify();
    }

    @Test
    void unspecifiedUnauthorizedResponseIsNotAssumedToBeRefreshable() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON).body("{}"));
        assertEquals(SendStatus.FAILED, sender.sendText("alice", "问题？").status());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @Test
    void logsSanitizedTruncatedErrorsAndMaskedUser(CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN)
                .header("X-Tps-trace-ID", "trace-1").contentType(MediaType.APPLICATION_JSON)
                .body("{\"err_code\":40034105,\"message\":\"test-token test-client-secret test-bot-secret "
                        + "x".repeat(250) + "\"}"));
        SendResult result = sender.sendText("alice", "问题？");
        assertTrue(result.message().length() <= 201);
        assertFalse(result.message().contains("test-token"));
        assertFalse(output.getAll().contains("test-token"));
        assertFalse(output.getAll().contains("test-client-secret"));
        assertFalse(output.getAll().contains("test-bot-secret"));
        assertFalse(output.getAll().contains("alice"));
        assertTrue(output.getAll().contains("40034105"));
        assertTrue(output.getAll().contains("trace-1"));
        assertTrue(output.getAll().contains("httpStatus=403"));
        server.verify();
    }
}
