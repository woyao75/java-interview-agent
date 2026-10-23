package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.entity.Question;
import com.example.agent.mapper.QuestionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuestionServiceTest {
    private final QuestionMapper questions = mock(QuestionMapper.class);
    private final QuestionHistoryService history = mock(QuestionHistoryService.class);
    private final QuestionService service = new QuestionService(questions, history);

    @Test
    void checksAllThirtyCandidatesBeforeDeclaringExhaustion() {
        when(questions.selectAllIds()).thenReturn(LongStream.rangeClosed(1, 30).boxed().toList());
        when(history.recentQuestionIds("alice")).thenReturn(
                LongStream.rangeClosed(1, 29).boxed().collect(Collectors.toSet()));
        when(questions.selectById(30L)).thenReturn(question(30L));

        assertEquals(30L, service.selectForUser("alice").orElseThrow().getId());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void exhaustedQuestionBankReturnsEmptyWithoutClearingHistory() {
        when(questions.selectAllIds()).thenReturn(List.of(1L, 2L));
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L, 2L));

        assertTrue(service.selectForUser("alice").isEmpty());
        verify(questions, never()).selectById(anyLong());
        verify(history, never()).recordAccepted(anyString(), anyLong(), any());
    }

    @Test
    void differentUsersHaveIndependentCandidates() {
        when(questions.selectAllIds()).thenReturn(List.of(1L, 2L));
        when(history.recentQuestionIds("alice")).thenReturn(Set.of(1L));
        when(history.recentQuestionIds("bob")).thenReturn(Set.of(2L));
        when(questions.selectById(1L)).thenReturn(question(1L));
        when(questions.selectById(2L)).thenReturn(question(2L));

        assertEquals(2L, service.selectForUser("alice").orElseThrow().getId());
        assertEquals(1L, service.selectForUser("bob").orElseThrow().getId());
    }

    @Test
    void previewDoesNotExposeAnswerOrTouchUserHistory() throws Exception {
        when(questions.selectAllIds()).thenReturn(List.of(1L));
        when(questions.selectById(1L)).thenReturn(question(1L));

        QuestionPreview preview = service.previewRandom().orElseThrow();
        String json = new ObjectMapper().writeValueAsString(preview);
        assertEquals(1L, preview.id());
        assertFalse(json.contains("answer"));
        assertFalse(json.contains("参考答案"));
        verifyNoInteractions(history);
    }

    @Test
    void emptyBankReturnsEmptyPreview() {
        when(questions.selectAllIds()).thenReturn(List.of());
        assertTrue(service.previewRandom().isEmpty());
        verifyNoInteractions(history);
    }

    @Test
    void databaseFailureIsNotReportedAsExhaustion() {
        when(questions.selectAllIds())
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));
        DependencyUnavailableException error = assertThrows(DependencyUnavailableException.class,
                service::previewRandom);
        assertEquals("QUESTION_DEPENDENCY_FAILURE", error.getCode());
    }

    @Test
    void disappearingQuestionIsReportedAsDependencyFailure() {
        when(questions.selectAllIds()).thenReturn(List.of(1L));
        when(questions.selectById(1L)).thenReturn(null);
        assertThrows(DependencyUnavailableException.class, service::previewRandom);
    }

    private Question question(long id) {
        Question question = new Question();
        question.setId(id);
        question.setCategory("JVM");
        question.setDifficulty(2);
        question.setContent("什么是 GC Roots？");
        question.setAnswer("参考答案：可达性分析的起点。");
        return question;
    }
}
