package com.example.agent.service;

import com.example.agent.config.HttpClientConfiguration;
import com.example.agent.config.LlmProperties;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class OpenAiCompatibleLlmServiceTest {
    private static final String ORIGINAL = "Java 17 中，什么是 GC Roots？";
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
    void sendsStandardRequestWithOnlyCategoryAndQuestionAndTrimsOuterWhitespace() throws Exception {
        String expected = "Java 17 中什么是 GC Roots？追问：循环引用必然泄漏吗？加油！";
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-api-key"))
                .andExpect(request -> {
                    JsonNode body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    assertEquals("test-model", body.path("model").asText());
                    assertFalse(body.path("stream").asBoolean());
                    assertEquals(2, body.path("messages").size());
                    assertEquals("system", body.at("/messages/0/role").asText());
                    assertEquals("user", body.at("/messages/1/role").asText());
                    JsonNode data = mapper.readTree(body.at("/messages/1/content").asText());
                    assertEquals(2, data.size());
                    assertEquals("JVM", data.path("category").asText());
                    assertEquals(ORIGINAL, data.path("question").asText());
                }).andRespond(withSuccess(response(" \n" + expected + "\n "), MediaType.APPLICATION_JSON));

        assertEquals(expected, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void timeoutFallsBackWithoutRetry() {
        server.expect(requestTo(URL)).andRespond(request -> {
            throw new SocketTimeoutException("private timeout detail");
        });

        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void emptyContentFallsBack() throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(response(" \n\t "), MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void overEightyCodePointsFallsBackWithoutTruncation() throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(response("问".repeat(81)), MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void countsSupplementaryCharactersAsOneCodePoint() throws Exception {
        String prefix = "问题？追问：为什么？加油！";
        String content = prefix + "😀".repeat(80 - prefix.codePointCount(0, prefix.length()));
        assertEquals(80, content.codePointCount(0, content.length()));
        assertTrue(content.length() > 80);
        server.expect(requestTo(URL)).andRespond(withSuccess(response(content), MediaType.APPLICATION_JSON));

        assertEquals(content, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void malformedJsonFallsBack() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{bad-json", MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void missingChoicesFallsBack() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void nonTextContentFallsBack() {
        server.expect(requestTo(URL)).andRespond(withSuccess(
                "{\"choices\":[{\"message\":{\"content\":[]}}]}", MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void emptyResponseFallsBack() {
        server.expect(requestTo(URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void fencedOutputFallsBack() throws Exception {
        server.expect(requestTo(URL)).andRespond(withSuccess(response("```\n问题\n```"), MediaType.APPLICATION_JSON));
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void httpFailureLogsReasonWithoutResponseOrCredential(CapturedOutput output) {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"private-model-response\"}"));

        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        assertTrue(output.getOut().contains("LLM_HTTP_ERROR"));
        assertFalse(output.getAll().contains("private-model-response"));
        assertFalse(output.getAll().contains("test-api-key"));
        server.verify();
    }

    @Test
    void disabledServiceDoesNotReadMissingTemplateOrRequestHttp() {
        properties.setEnabled(false);
        properties.setPromptLocation("classpath:does-not-exist.txt");
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void missingApiKeyFallsBackWithoutRequestHttp() {
        properties.setApiKey(" ");
        assertEquals(ORIGINAL, service().polish("JVM", ORIGINAL));
        server.verify();
    }

    @Test
    void fallbackKeepsCompleteOriginalEvenIfItExceedsModelLimit() {
        properties.setEnabled(false);
        String longOriginal = "题干".repeat(50);
        assertEquals(longOriginal, service().polish("JVM", longOriginal));
        server.verify();
    }

    @Test
    void enabledServiceFailsAtConstructionIfTemplateMissingEvenWithoutApiKey() {
        properties.setApiKey("");
        properties.setPromptLocation("classpath:does-not-exist.txt");
        IllegalStateException error = assertThrows(IllegalStateException.class, this::service);
        assertTrue(error.getMessage().contains("llm.prompt-location"));
        server.verify();
    }

    @Test
    void readsUtf8PromptInsideJarWithoutConvertingToFile(@TempDir Path directory) throws Exception {
        Path jar = directory.resolve("prompt.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("prompts/custom.txt"));
            output.write("只润色问题，不输出答案。".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        properties.setPromptLocation("classpath:prompts/custom.txt");
        server.expect(requestTo(URL)).andExpect(request -> {
            JsonNode body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString());
            assertEquals("只润色问题，不输出答案。", body.at("/messages/0/content").asText());
        }).andRespond(withSuccess(response("什么是 GC Roots？追问：循环引用如何处理？加油！"),
                MediaType.APPLICATION_JSON));

        // 关闭临时类加载器以释放 Windows 下的 JAR 文件句柄。
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            LlmService llm = new OpenAiCompatibleLlmService(client, mapper, properties,
                    new DefaultResourceLoader(loader));
            assertNotEquals(ORIGINAL, llm.polish("JVM", ORIGINAL));
        }
        server.verify();
    }

    @Test
    void enabledServiceRejectsEmptyTemplate(@TempDir Path directory) throws Exception {
        Path template = directory.resolve("empty.txt");
        Files.writeString(template, " \n", StandardCharsets.UTF_8);
        properties.setPromptLocation(template.toUri().toString());
        assertThrows(IllegalStateException.class, this::service);
        server.verify();
    }

    private OpenAiCompatibleLlmService service() {
        return new OpenAiCompatibleLlmService(client, mapper, properties, new DefaultResourceLoader());
    }

    private String response(String content) throws Exception {
        return mapper.writeValueAsString(Map.of("choices", List.of(
                Map.of("message", Map.of("content", content)))));
    }
}
