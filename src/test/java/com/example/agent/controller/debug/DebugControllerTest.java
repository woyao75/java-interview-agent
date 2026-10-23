package com.example.agent.controller.debug;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.common.GlobalExceptionHandler;
import com.example.agent.config.PushProperties;
import com.example.agent.controller.qq.QqWebhookController;
import com.example.agent.dto.BatchStatus;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.dto.PushOutcome;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.dto.UserPushResult;
import com.example.agent.service.KnownUserService;
import com.example.agent.service.PushService;
import com.example.agent.service.QuestionService;
import com.example.agent.util.QqSignatureUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DebugControllerTest {
    private final PushService pushes = mock(PushService.class);
    private final QuestionService questions = mock(QuestionService.class);
    private final KnownUserService users = mock(KnownUserService.class);
    private final PushProperties properties = new PushProperties();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new DebugController(pushes, questions, users, properties))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void explicitManualCallWorksWhileScheduleDisabledAndNoUsersReturnsEmptyList() throws Exception {
        when(pushes.pushOnce()).thenReturn(batch(BatchStatus.COMPLETED, List.of()));
        mvc.perform(post("/api/push/once")).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.users").isEmpty())
                .andExpect(jsonPath("$.data.acceptedCount").value(0));
        verify(pushes).pushOnce();
    }

    @Test
    void perUserSkipReasonIsReturnedInsideBatch() throws Exception {
        UserPushResult skip = new UserPushResult("alice", 1L, 1L, PushOutcome.SKIPPED_UNKNOWN,
                "SKIPPED_UNKNOWN", "当天未知结果待核对", null, false);
        when(pushes.pushOnce()).thenReturn(batch(BatchStatus.COMPLETED, List.of(skip)));
        mvc.perform(post("/api/push/once")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.skippedCount").value(1))
                .andExpect(jsonPath("$.data.users[0].reasonCode").value("SKIPPED_UNKNOWN"));
    }

    @Test
    void busyDependencyAndPartialFailuresKeepAppropriateHttpStatusAndBatchData() throws Exception {
        BatchStatus[] statuses = {BatchStatus.SKIPPED_BUSY, BatchStatus.DEPENDENCY_FAILURE, BatchStatus.PARTIAL_FAILURE};
        int[] http = {409, 503, 500};
        for (int index = 0; index < statuses.length; index++) {
            when(pushes.pushOnce()).thenReturn(batch(statuses[index], List.of()));
            mvc.perform(post("/api/push/once")).andExpect(status().is(http[index]))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.data.status").value(statuses[index].name()));
        }
    }

    @Test
    void previewExcludesAnswerAndDoesNotTriggerPush() throws Exception {
        when(questions.generatePreview()).thenReturn(new QuestionPreview(null, "JVM", 2, "问题？"));
        mvc.perform(get("/api/question/random")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("问题？"))
                .andExpect(jsonPath("$.data.answer").doesNotExist());
        mvc.perform(post("/api/question/generate")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("问题？"))
                .andExpect(jsonPath("$.data.answer").doesNotExist());
        verifyNoInteractions(pushes);
    }

    @Test
    void emptyPreviewAndUnavailableUserStorageAreNotWrappedAsHttp200() throws Exception {
        when(questions.generatePreview()).thenThrow(new DependencyUnavailableException("LLM_DISABLED", "模型未启用", null));
        mvc.perform(get("/api/question/random")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("LLM_DISABLED"));
        mvc.perform(post("/api/question/generate")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("LLM_DISABLED"));
        when(users.listUsers()).thenThrow(new DependencyUnavailableException("REDIS_DOWN", "不可用", null));
        mvc.perform(get("/api/qq/users")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("REDIS_DOWN"));
    }

    @Test
    void usersResponseIncludesCurrentAppNamespace() throws Exception {
        when(users.listUsers()).thenReturn(List.of("alice"));
        mvc.perform(get("/api/qq/users")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.appId").value("local-mock"))
                .andExpect(jsonPath("$.data.users[0]").value("alice"));
    }

    @Test
    void defaultModeRegistersNeitherDebugControllerNorWebhook() {
        runner().run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(DebugController.class).doesNotHaveBean(QqWebhookController.class));
        runner().withPropertyValues("debug.api-enabled=true").run(context -> assertThat(context)
                .hasNotFailed().hasSingleBean(DebugController.class).doesNotHaveBean(QqWebhookController.class));
        runner().withPropertyValues("push.qq.mode=real").run(context -> assertThat(context)
                .hasNotFailed().hasSingleBean(QqWebhookController.class).doesNotHaveBean(DebugController.class));
    }

    private WebApplicationContextRunner runner() {
        return new WebApplicationContextRunner().withUserConfiguration(DebugController.class, QqWebhookController.class)
                .withBean(PushService.class, () -> pushes).withBean(QuestionService.class, () -> questions)
                .withBean(KnownUserService.class, () -> users).withBean(PushProperties.class, () -> properties)
                .withBean(ObjectMapper.class, ObjectMapper::new).withBean(QqSignatureUtil.class, QqSignatureUtil::new)
                .withBean(Clock.class, Clock::systemUTC);
    }

    private PushBatchResult batch(BatchStatus status, List<UserPushResult> results) {
        return PushBatchResult.of(status, status.name(), "批次结果", LocalDate.of(2026, 10, 23), results);
    }
}
