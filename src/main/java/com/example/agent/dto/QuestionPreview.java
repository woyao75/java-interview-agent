package com.example.agent.dto;

import com.example.agent.entity.Question;

public record QuestionPreview(Long id, String category, Integer difficulty, String content) {
    public static QuestionPreview from(Question question) {
        return new QuestionPreview(question.getId(), question.getCategory(),
                question.getDifficulty(), question.getContent());
    }
}
