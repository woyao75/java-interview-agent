package com.example.agent.service;

import com.example.agent.common.AppException;
import com.example.agent.config.HttpClientConfiguration;
import com.example.agent.config.LlmProperties;
import com.example.agent.dto.GeneratedQuestion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.*;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class OpenAiCompatibleLlmServiceTest {
    private static final String URL = "https://llm.example/v1/chat/completions";
    private final ObjectMapper mapper = new ObjectMapper();
    private LlmProperties properties;
    private RestTemplate client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        properties = new LlmProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-api-key");
        properties.setBaseUrl("https://llm.example/v1///");
        properties.setModel("test-model");
        client = new HttpClientConfiguration().llmRestTemplate(new RestTemplateBuilder(), properties);
        server = MockRestServiceServer.bindTo(client).build();
    }

    @Test
    void sendsStandardGenerationRequestWithOnlyHistoricalQuestionsAndParsesArchiveAnswer() throws Exception {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(request -> {
                    JsonNode body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    assertEquals("test-model", body.path("model").asText());
                    assertFalse(body.path("stream").asBoolean());
                    assertEquals(2, body.path("messages").size());
                    assertEquals("system", body.at("/messages/0/role").asText());
                    JsonNode data = mapper.readTree(body.at("/messages/1/content").asText());
                    assertEquals(1, data.size());
                    assertEquals("旧问题？", data.at("/recent_questions/0").asText());
                    assertFalse(data.has("answer"));
                    assertFalse(data.has("openid"));
                }).andRespond(withSuccess(response(question("  什么是 GC Roots？  ")), MediaType.APPLICATION_JSON));
        GeneratedQuestion result = service().generate(List.of("旧问题？"));
        assertEquals("什么是 GC Roots？", result.content());
        assertEquals("可达性分析的起点。", result.answer());
        assertEquals(2, result.difficulty());
        server.verify();
    }

    @Test
    void timeoutFailsWithoutRetryOrFallback() {
        server.expect(requestTo(URL)).andRespond(request -> { throw new SocketTimeoutException("private detail"); });
        assertFailure("LLM_TIMEOUT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "{}", "{bad-json", "null", "[]", "```json\n{}\n```",
            "{\"category\":\"JVM\",\"difficulty\":2,\"content\":\"问题？\",\"answer\":\"答案\",\"extra\":1}",
            "{\"category\":\"JVM\",\"difficulty\":2,\"content\":\"问题？\"}",
            "{\"category\":\"JVM\",\"difficulty\":\"2\",\"content\":\"问题？\",\"answer\":\"答案\"}",
            "{\"category\":\"JVM\",\"difficulty\":2,\"difficulty\":3,\"content\":\"问题？\",\"answer\":\"答案\"}",
            "{\"category\":\"JVM\",\"difficulty\":2,\"content\":\"问题？\",\"answer\":\"答案\"}{}"})
    void invalidInnerJsonFailsRatherThanUsingLocalQuestions(String content) throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));
        assertThrows(AppException.class, () -> service().generate(List.of()));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{bad-json", "{\"choices\":[{\"message\":{\"content\":[]}}]}", ""})
    void invalidOuterResponseFails(String body) {
        server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThrows(AppException.class, () -> service().generate(List.of()));
        server.verify();
    }

    @Test
    void overEightyCodePointsIsRejectedWithoutTruncation() throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(response(question("问".repeat(81))), MediaType.APPLICATION_JSON));
        assertFailure("LLM_QUESTION_INVALID");
    }

    @Test
    void countsSupplementaryCharactersAsOneCodePoint() throws Exception {
        String text = "问题？" + "😀".repeat(77);
        server.expect(requestTo(URL)).andRespond(withSuccess(response(question(text)), MediaType.APPLICATION_JSON));
        assertEquals(text, service().generate(List.of()).content());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"difficulty", "category", "answer", "content"})
    void validatesRequiredDomainFields(String field) throws Exception {
        Map<String, Object> data = new java.util.HashMap<>(Map.of("category", "JVM", "difficulty", 2,
                "content", "问题？", "answer", "答案"));
        data.put(field, switch (field) { case "difficulty" -> 4; case "category" -> "无效分类"; default -> " "; });
        server.expect(requestTo(URL)).andRespond(withSuccess(response(mapper.writeValueAsString(data)), MediaType.APPLICATION_JSON));
        assertFailure("LLM_QUESTION_INVALID");
    }

    @Test
    void rejectsExcessiveAnswer() throws Exception {
        String data = mapper.writeValueAsString(Map.of("category", "JVM", "difficulty", 2,
                "content", "问题？", "answer", "答".repeat(4001)));
        server.expect(requestTo(URL)).andRespond(withSuccess(response(data), MediaType.APPLICATION_JSON));
        assertFailure("LLM_QUESTION_INVALID");
    }

    @Test
    void httpFailureLogsOnlyReasonNotResponseOrCredential(CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .body("private-model-response"));
        assertFailure("LLM_HTTP_ERROR");
        assertTrue(output.getAll().contains("LLM_HTTP_ERROR"));
        assertFalse(output.getAll().contains("private-model-response"));
        assertFalse(output.getAll().contains("test-api-key"));
    }

    @Test
    void disabledServiceDoesNotLoadTemplateOrCallHttpAndReturnsExplicitFailure() {
        properties.setEnabled(false);
        properties.setPromptLocation("classpath:missing.txt");
        assertFailure("LLM_DISABLED");
    }

    @Test
    void missingApiKeyDoesNotCallHttpAndReturnsExplicitFailure() {
        properties.setApiKey(" ");
        assertFailure("LLM_KEY_MISSING");
    }

    @Test
    void enabledServiceFailsAtStartupIfTemplateMissingEvenWithoutKey() {
        properties.setApiKey("");
        properties.setPromptLocation("classpath:missing.txt");
        assertTrue(assertThrows(IllegalStateException.class, this::service).getMessage().contains("llm.prompt-location"));
        server.verify();
    }

    @Test
    void readsUtf8PromptInsideJarWithoutGetFile(@TempDir Path directory) throws Exception {
        Path jar = directory.resolve("prompt.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("prompts/custom.txt"));
            output.write("生成一道题，返回 JSON。".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        properties.setPromptLocation("classpath:prompts/custom.txt");
        server.expect(requestTo(URL)).andExpect(request -> {
            JsonNode body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            assertEquals("生成一道题，返回 JSON。", body.at("/messages/0/content").asText());
        }).andRespond(withSuccess(response(question("什么是 GC Roots？")), MediaType.APPLICATION_JSON));
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            LlmService llm = new OpenAiCompatibleLlmService(client, mapper, properties, new DefaultResourceLoader(loader));
            assertEquals("JVM", llm.generate(List.of()).category());
        }
        server.verify();
    }

    @Test
    void rejectsEmptyTemplate(@TempDir Path directory) throws Exception {
        Path template = directory.resolve("empty.txt");
        Files.writeString(template, "  ", StandardCharsets.UTF_8);
        properties.setPromptLocation(template.toUri().toString());
        assertThrows(IllegalStateException.class, this::service);
    }

    private void assertFailure(String code) {
        assertEquals(code, assertThrows(AppException.class, () -> service().generate(List.of())).getCode());
        server.verify();
    }

    private OpenAiCompatibleLlmService service() {
        return new OpenAiCompatibleLlmService(client, mapper, properties, new DefaultResourceLoader());
    }

    private String question(String content) throws Exception {
        return mapper.writeValueAsString(Map.of("category", "JVM", "difficulty", 2,
                "content", content, "answer", "可达性分析的起点。"));
    }

    private String response(String content) throws Exception {
        return mapper.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", content)))));
    }
}
