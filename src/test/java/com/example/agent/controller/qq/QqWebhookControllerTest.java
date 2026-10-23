package com.example.agent.controller.qq;

import com.example.agent.common.GlobalExceptionHandler;
import com.example.agent.config.PushProperties;
import com.example.agent.service.KnownUserService;
import com.example.agent.util.QqSignatureUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class QqWebhookControllerTest {
    private static final String TS = "1725442341";
    private static final String SECRET = "naOC0ocQE3shWLAfffVLB1rhYPG7";
    private static final String BODY = "{ \"op\": 0,\"d\": {}, \"t\": \"GATEWAY_EVENT_NAME\"}";
    private static final String SIGNATURE = "2eb9983ebb8bb209e78fd095942f58e442656656e7975d01e64f9023a84b7c9642"
            + "90fdd40e5500c33867ccfe9563b7e0b6bac0e1d42c13e787b304fd51f71102";
    private final PushProperties properties = new PushProperties();
    private final KnownUserService users = mock(KnownUserService.class);
    private final QqSignatureUtil signatures = new QqSignatureUtil();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        properties.getQq().setAppId("11111111");
        properties.getQq().setBotSecret(SECRET);
        mvc = mvc(Instant.ofEpochSecond(Long.parseLong(TS)));
    }

    @Test
    void ordinaryVectorPreservesBodySpacesAndReturnsBareAck() throws Exception {
        mvc.perform(request(BODY).header("X-Signature-Timestamp", TS)
                        .header("X-Signature-Ed25519", SIGNATURE))
                .andExpect(status().isOk()).andExpect(content().json("{\"op\":12}", true))
                .andExpect(jsonPath("$.success").doesNotExist());
        verifyNoInteractions(users);
    }

    @Test
    void handshakeWorksWithoutOrdinarySignatureHeadersAndIgnoresEventFreshness() throws Exception {
        properties.getQq().setBotSecret("DG5g3B4j9X2KOErG");
        mvc = mvc(Instant.parse("2026-10-23T01:00:00Z"));
        mvc.perform(request("{\"d\":{\"plain_token\":\"Arq0D5A61EgUu4OxUvOp\",\"event_ts\":\"1725442341\"},\"op\":13}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"plain_token\":\"Arq0D5A61EgUu4OxUvOp\",\"signature\":\""
                        + "87befc99c42c651b3aac0278e71ada338433ae26fcb24307bdc5ad38c1adc2d01b"
                        + "cfcadc0842edac85e85205028a1132afe09280305f13aa6909ffc2d652c706\"}", true));
        verifyNoInteractions(users);
    }

    @Test
    void changedWhitespaceOrSingleByteFailsVerification() throws Exception {
        mvc.perform(request(BODY.replace("{ ", "{")).header("X-Signature-Timestamp", TS)
                .header("X-Signature-Ed25519", SIGNATURE)).andExpect(status().isUnauthorized());
        mvc.perform(request(BODY.replace("GATEWAY", "HATEWAY")).header("X-Signature-Timestamp", TS)
                .header("X-Signature-Ed25519", SIGNATURE)).andExpect(status().isUnauthorized());
    }

    @Test
    void ordinaryMissingSignatureInvalidHexAndWrongAppAreUnauthorized() throws Exception {
        mvc.perform(request(BODY)).andExpect(status().isUnauthorized());
        mvc.perform(request(BODY).header("X-Signature-Timestamp", TS)
                .header("X-Signature-Ed25519", "z".repeat(128))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/qq/webhook").contentType(MediaType.APPLICATION_JSON).content(BODY)
                .header("X-Bot-Appid", "other")).andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
    }

    @Test
    void timestampBoundaryIsInclusiveAndStaleOrFutureEventsAreRejected() throws Exception {
        mvc = mvc(Instant.ofEpochSecond(Long.parseLong(TS) + 300));
        mvc.perform(signed(BODY)).andExpect(status().isOk());
        mvc = mvc(Instant.ofEpochSecond(Long.parseLong(TS) + 301));
        mvc.perform(signed(BODY)).andExpect(status().isUnauthorized());
        mvc = mvc(Instant.ofEpochSecond(Long.parseLong(TS) - 301));
        mvc.perform(signed(BODY)).andExpect(status().isUnauthorized());
    }

    @Test
    void malformedJsonMissingOpDuplicateOpAndHandshakeMissingFieldsAreBadRequests() throws Exception {
        for (String body : new String[]{"{bad", "{}", "{\"op\":13,\"op\":0}",
                "{\"op\":13,\"d\":{}}", "{\"op\":\"13\"}", "{\"op\":0}{}"}) {
            mvc.perform(request(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(signed("{\"op\":0,\"d\":{}}" )).andExpect(status().isBadRequest());
    }

    @Test
    void c2cUsesUserOpenidAndPrefersOuterEventId() throws Exception {
        String body = "{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\",\"id\":\"event-1\","
                + "\"d\":{\"id\":\"message-1\",\"author\":{\"id\":\"other-id\",\"user_openid\":\"alice\"}}}";
        mvc.perform(signed(body)).andExpect(status().isOk()).andExpect(content().json("{\"op\":12}", true));
        verify(users).registerEvent("alice", "event-1");
    }

    @Test
    void c2cFallsBackToEventTypeAndMessageId() throws Exception {
        String body = "{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\","
                + "\"d\":{\"id\":\"message-1\",\"author\":{\"user_openid\":\"alice\"}}}";
        mvc.perform(signed(body)).andExpect(status().isOk());
        verify(users).registerEvent("alice", "C2C_MESSAGE_CREATE:message-1");
    }

    @Test
    void missingC2cUserOrIdentityIsNotSilentlyAcknowledged() throws Exception {
        for (String body : new String[]{
                "{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\",\"id\":\"e\",\"d\":{\"author\":{\"id\":\"qq-number\"}}}",
                "{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\",\"d\":{\"author\":{\"user_openid\":\"alice\"}}}"}) {
            mvc.perform(signed(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(users);
    }

    @Test
    void redisFailureReturns503WithoutResultWrapper() throws Exception {
        doThrow(new com.example.agent.common.DependencyUnavailableException("REDIS_DOWN", "不可用", null))
                .when(users).registerEvent("alice", "e");
        mvc.perform(signed("{\"op\":0,\"t\":\"C2C_MESSAGE_CREATE\",\"id\":\"e\","
                        + "\"d\":{\"author\":{\"user_openid\":\"alice\"}}}"))
                .andExpect(status().isServiceUnavailable()).andExpect(content().string(""));
    }

    private MockMvc mvc(Instant now) {
        return MockMvcBuilders.standaloneSetup(new QqWebhookController(new ObjectMapper(), signatures,
                users, properties, Clock.fixed(now, ZoneOffset.UTC)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private MockHttpServletRequestBuilder request(String body) {
        return post("/api/qq/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Bot-Appid", "11111111").content(body.getBytes(StandardCharsets.UTF_8));
    }

    private MockHttpServletRequestBuilder signed(String body) {
        return request(body).header("X-Signature-Timestamp", TS).header("X-Signature-Ed25519",
                signatures.sign(properties.getQq().getBotSecret(), (TS + body).getBytes(StandardCharsets.UTF_8)));
    }
}
