package com.example.agent.service;

import com.example.agent.common.QqTokenException;
import com.example.agent.config.LlmProperties;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AdversarialProtocolTest {
    private static final String MESSAGE = "\"id\":\"m1\",\"timestamp\":\"2026-10-23T09:00:00+08:00\"";

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"err_code\":40054013,\"err_code\":0,", "{\"id\":\"duplicate\",",
            "TRAILING", "SECOND_OBJECT"
    })
    void ambiguousQqResponseIsUnknownAndNeverRetried(String variant) {
        String body = switch (variant) {
            case "TRAILING" -> "{" + MESSAGE + "} garbage";
            case "SECOND_OBJECT" -> "{" + MESSAGE + "}{\"err_code\":40054013}";
            default -> variant + MESSAGE + "}";
        };
        RestTemplate client = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("https://api.bot.qq.com/v2/users/alice/messages"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        QqTokenService tokens = mock(QqTokenService.class);
        when(tokens.getAccessToken()).thenReturn("test-token");
        SendResult result = sender(client, tokens).sendText("alice", "问题？");
        assertEquals(SendStatus.UNKNOWN, result.status());
        assertNull(result.messageId());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"err_code\":-1", "\"code\":\"-999\"", "\"err_code\":0,\"code\":123"})
    void anyExplicitNonzeroBusinessCodeOverridesCompleteSuccessFields(String error) {
        RestTemplate client = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("https://api.bot.qq.com/v2/users/alice/messages"))
                .andRespond(withSuccess("{" + error + "," + MESSAGE + "}", MediaType.APPLICATION_JSON));
        QqTokenService tokens = mock(QqTokenService.class);
        when(tokens.getAccessToken()).thenReturn("test-token");
        SendResult result = sender(client, tokens).sendText("alice", "问题？");
        assertEquals(SendStatus.FAILED, result.status());
        assertNull(result.messageId());
        verify(tokens, never()).invalidate();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"code\":123,\"code\":0,\"access_token\":\"t\",\"expires_in\":7200}",
            "{\"access_token\":\"t\",\"expires_in\":7200}{}",
            "{\"access_token\":\"t\",\"expires_in\":7200} garbage"
    })
    @SuppressWarnings("unchecked")
    void ambiguousTokenResponseNeverEntersCache(String body) {
        RestTemplate client = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("https://api.bot.qq.com/app/getAppAccessToken"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        PushProperties properties = new PushProperties();
        properties.getQq().setClientSecret("test-secret");
        QqTokenService tokens = new QqTokenService(client, redis, new ObjectMapper(), properties);
        QqTokenException failure = assertThrows(QqTokenException.class, tokens::getAccessToken);
        assertEquals("TOKEN_RESPONSE_INVALID", failure.getCode());
        verify(values, never()).set(anyString(), anyString(), any(Duration.class));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"choices\":[{\"message\":{\"content\":\"不能采用\",\"content\":\"问题？加油！\"}}]}",
            "{\"choices\":[{\"message\":{\"content\":\"问题？加油！\"}}]}{}"
    })
    void ambiguousLlmResponseFailsWithoutLocalFallback(String body) {
        RestTemplate client = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("https://llm.example/v1/chat/completions"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        LlmProperties properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-key");
        properties.setBaseUrl("https://llm.example/v1/");
        LlmService llm = new OpenAiCompatibleLlmService(client, new ObjectMapper(), properties,
                new DefaultResourceLoader());
        com.example.agent.common.AppException error = assertThrows(com.example.agent.common.AppException.class,
                () -> llm.generate(java.util.List.of()));
        assertEquals("LLM_JSON_INVALID", error.getCode());
        server.verify();
    }

    private RealQqSender sender(RestTemplate client, QqTokenService tokens) {
        return new RealQqSender(client, tokens,
                new QqMessageThrottler(Duration.ofMillis(2100), () -> 0L, ignored -> fail("不应重试")),
                new ObjectMapper(), new PushProperties());
    }
}
