package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.controller.qq.QqWebhookController;
import com.example.agent.util.QqSignatureUtil;
import com.example.agent.util.RedisKeys;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class KnownUserServiceTest {
    private final PushProperties properties = new PushProperties();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Map<String, Set<String>> members = new HashMap<>();
    private final Map<String, Duration> processed = new HashMap<>();
    private SetOperations<String, String> sets;
    private ValueOperations<String, String> values;
    private KnownUserService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        sets = mock(SetOperations.class);
        values = mock(ValueOperations.class);
        when(redis.opsForSet()).thenReturn(sets);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.hasKey(anyString())).thenAnswer(call -> processed.containsKey(call.getArgument(0)));
        when(sets.members(anyString())).thenAnswer(call -> new HashSet<>(set(call.getArgument(0))));
        when(sets.add(anyString(), anyString())).thenAnswer(call ->
                set(call.getArgument(0)).add(call.getArgument(1)) ? 1L : 0L);
        doAnswer(call -> {
            processed.put(call.getArgument(0), call.getArgument(2));
            return null;
        }).when(values).set(anyString(), eq("1"), any(Duration.class));
        service = new KnownUserService(redis, properties);
    }

    @Test
    void registerIsIdempotentAndNamespacesUsersAndEventTtlByApp() {
        service.registerEvent("alice", "e1");
        service.registerEvent("alice", "e1");
        assertEquals(List.of("alice"), service.listUsers());
        assertEquals(Duration.ofHours(24), processed.get("qq:processed_event:local-mock:e1"));
        verify(sets, times(1)).add("qq:known_users:local-mock", "alice");
        verify(redis, never()).expire(eq("qq:known_users:local-mock"), any(Duration.class));

        properties.getQq().setAppId("another-app");
        assertTrue(service.listUsers().isEmpty());
        service.registerEvent("bob", "e1");
        assertEquals(List.of("bob"), service.listUsers());
        assertTrue(processed.containsKey("qq:processed_event:another-app:e1"));
    }

    @Test
    void failedRegistrationDoesNotMarkEventAndCanBeRetried() {
        doThrow(new DataAccessResourceFailureException("redis down"))
                .when(sets).add("qq:known_users:local-mock", "alice");
        assertThrows(DependencyUnavailableException.class, () -> service.registerEvent("alice", "e1"));
        assertTrue(processed.isEmpty());
        assertTrue(members.isEmpty());
        doAnswer(call -> set(call.getArgument(0)).add(call.getArgument(1)) ? 1L : 0L)
                .when(sets).add("qq:known_users:local-mock", "alice");
        service.registerEvent("alice", "e1");
        assertEquals(List.of("alice"), service.listUsers());
        assertTrue(processed.containsKey("qq:processed_event:local-mock:e1"));
    }

    @Test
    void callbackMarkerFailureReturns503ThenReplayRegistersAndAcknowledges() throws Exception {
        properties.getQq().setBotSecret("test-bot-secret");
        QqSignatureUtil signatures = new QqSignatureUtil();
        String timestamp = "1792717200";
        String body = "{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\",\"id\":\"event1\","
                + "\"d\":{\"author\":{\"user_openid\":\"alice\"}}}";
        String signature = signatures.sign(properties.getQq().getBotSecret(),
                (timestamp + body).getBytes(StandardCharsets.UTF_8));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new QqWebhookController(new ObjectMapper(), signatures,
                service, properties, Clock.fixed(Instant.ofEpochSecond(Long.parseLong(timestamp)), ZoneOffset.UTC)))
                .build();
        doThrow(new DataAccessResourceFailureException("marker write failed")).doAnswer(call -> {
            processed.put(call.getArgument(0), call.getArgument(2));
            return null;
        }).when(values).set(anyString(), eq("1"), any(Duration.class));

        for (int attempt = 0; attempt < 3; attempt++) {
            mvc.perform(post("/api/qq/webhook").contentType(MediaType.APPLICATION_JSON)
                            .header("X-Bot-Appid", "local-mock").header("X-Signature-Timestamp", timestamp)
                            .header("X-Signature-Ed25519", signature).content(body.getBytes(StandardCharsets.UTF_8)))
                    .andExpect(status().is(attempt == 0 ? 503 : 200));
            assertEquals(List.of("alice"), service.listUsers());
            if (attempt == 0) {
                assertTrue(processed.isEmpty());
            }
        }
        assertEquals(1, set(RedisKeys.knownUsers("local-mock")).size());
        verify(sets, times(2)).add("qq:known_users:local-mock", "alice");
    }

    @Test
    void nullOrFailedRedisReadIsNotTreatedAsNoUsers() {
        when(sets.members(anyString())).thenReturn(null);
        assertThrows(DependencyUnavailableException.class, service::listUsers);
        when(sets.members(anyString())).thenThrow(new DataAccessResourceFailureException("redis down"));
        assertThrows(DependencyUnavailableException.class, service::listUsers);
    }

    private Set<String> set(String key) {
        return members.computeIfAbsent(key, ignored -> new HashSet<>());
    }
}
