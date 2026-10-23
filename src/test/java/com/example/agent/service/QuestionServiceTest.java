package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.GeneratedQuestion;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.entity.Question;
import com.example.agent.repository.QuestionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuestionServiceTest {
    private final QuestionRepository questions = mock(QuestionRepository.class);
    private final QuestionHistoryService history = mock(QuestionHistoryService.class);
    private final LlmService llm = mock(LlmService.class);
    private final QuestionService service = new QuestionService(questions, history, llm,
            Clock.fixed(Instant.parse("2026-10-23T01:00:00Z"), ZoneOffset.UTC), new PushProperties());
    private final GeneratedQuestion generated = new GeneratedQuestion("JVM", 2, "什么是 GC Roots？", "可达性分析的起点。");

    @BeforeEach
    void setUp() {
        when(history.recentQuestionIds(anyString())).thenReturn(Set.of());
        when(llm.generate(anyList())).thenReturn(generated);
        when(questions.insert(any(Question.class))).thenAnswer(call -> {
            call.<Question>getArgument(0).setId(1000L);
            return 1;
        });
    }

    @Test
    void generatesNewQuestionAndArchivesAnswerInsteadOfSelectingLocalBank() {
        Question question = service.generateForUser("alice").orElseThrow();
        assertEquals(1000L, question.getId());
        assertEquals(generated.content(), question.getContent());
        assertEquals(generated.answer(), question.getAnswer());
        assertEquals(LocalDateTime.of(2026, 10, 23, 9, 0), question.getCreatedAt());
        verify(llm).generate(List.of());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void duplicateIgnoresWidthWhitespaceCaseAndPunctuationAndDoesNotArchive() {
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L));
        when(questions.selectBatchIds(Set.of(1L))).thenReturn(List.of(archived(1L, "什么是 ｇｃ　ＲＯＯＴＳ ?")));
        assertTrue(service.generateForUser("alice").isEmpty());
        verify(questions, never()).insert(any(Question.class));
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void differentUsersHaveIndependentGenerationExclusionsAndNoBankExhaustion() {
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L));
        when(questions.selectBatchIds(Set.of(1L))).thenReturn(List.of(archived(1L, generated.content())));
        assertTrue(service.generateForUser("alice").isEmpty());
        assertEquals(generated.content(), service.generateForUser("bob").orElseThrow().getContent());
        verify(llm).generate(List.of(generated.content()));
        verify(llm).generate(List.of());
    }

    @Test
    void sendsOnlyPastQuestionContentsToModelNotAnswersOrUserId() {
        when(history.recentQuestionIds("alice-private-openid")).thenReturn(Set.of(1L));
        when(questions.selectBatchIds(Set.of(1L))).thenReturn(List.of(archived(1L, "什么是内存屏障？")));
        service.generateForUser("alice-private-openid").orElseThrow();
        verify(llm).generate(List.of("什么是内存屏障？"));
    }

    @Test
    void previewGeneratesWithoutPersistingHistoryOrExposingAnswer() throws Exception {
        QuestionPreview preview = service.generatePreview();
        String json = new ObjectMapper().writeValueAsString(preview);
        assertNull(preview.id());
        assertEquals(generated.content(), preview.content());
        assertFalse(json.contains("answer"));
        assertFalse(json.contains(generated.answer()));
        verifyNoInteractions(questions, history);
    }

    @Test
    void unavailableModelNeverFallsBackToLocalQuestions() {
        when(llm.generate(anyList())).thenThrow(new DependencyUnavailableException("LLM_TIMEOUT", "超时", null));
        assertEquals("LLM_TIMEOUT", assertThrows(DependencyUnavailableException.class,
                () -> service.generateForUser("alice")).getCode());
        verifyNoInteractions(questions);
    }

    @Test
    void redisFailurePreventsModelCallAndArchive() {
        when(history.recentQuestionIds("alice")).thenThrow(new DependencyUnavailableException("REDIS_DOWN", "故障", null));
        assertThrows(DependencyUnavailableException.class, () -> service.generateForUser("alice"));
        verifyNoInteractions(llm, questions);
    }

    @Test
    void missingHistoricalArchiveFailsClosedRatherThanSkippingDedup() {
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L));
        when(questions.selectBatchIds(Set.of(1L))).thenReturn(List.of());
        assertEquals("QUESTION_HISTORY_READ_FAILED", assertThrows(DependencyUnavailableException.class,
                () -> service.generateForUser("alice")).getCode());
        verifyNoInteractions(llm);
    }

    @Test
    void failedArchiveIsNotReturnedAsUsableQuestion() {
        when(questions.insert(any(Question.class))).thenThrow(new DataAccessResourceFailureException("redis down"));
        assertEquals("QUESTION_ARCHIVE_FAILED", assertThrows(DependencyUnavailableException.class,
                () -> service.generateForUser("alice")).getCode());
    }

    @Test
    void unsuccessfulInsertCannotProduceUsableQuestion() {
        when(questions.insert(any(Question.class))).thenReturn(0);
        assertThrows(DependencyUnavailableException.class, () -> service.generateForUser("alice"));
    }

    private Question archived(long id, String text) {
        Question question = new Question();
        question.setId(id);
        question.setContent(text);
        question.setAnswer("private-answer");
        return question;
    }
}
