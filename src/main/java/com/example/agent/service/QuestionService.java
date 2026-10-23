package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.entity.Question;
import com.example.agent.mapper.QuestionMapper;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;

@Service
public class QuestionService {
    private final QuestionMapper questions;
    private final QuestionHistoryService history;

    public QuestionService(QuestionMapper questions, QuestionHistoryService history) {
        this.questions = questions;
        this.history = history;
    }

    public Optional<Question> selectForUser(String userOpenid) {
        Set<Long> excluded = history.recentQuestionIds(userOpenid);
        // 必须过滤完整 ID 集合，不能用少量随机样本判断题库耗尽。
        List<Long> candidates = allIds().stream().filter(id -> !excluded.contains(id)).toList();
        return selectDetail(candidates);
    }

    public Optional<QuestionPreview> previewRandom() {
        // 预览不读取或修改用户历史，也不访问每日推送状态。
        return selectDetail(allIds()).map(QuestionPreview::from);
    }

    private List<Long> allIds() {
        try {
            return List.copyOf(Objects.requireNonNull(questions.selectAllIds()));
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
    }

    private Optional<Question> selectDetail(List<Long> candidates) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        Long id = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        try {
            Question question = questions.selectById(id);
            if (question == null || !id.equals(question.getId()) || question.getContent() == null
                    || question.getContent().isBlank()) {
                throw new IllegalStateException("题目在选择期间被删除或题干无效");
            }
            return Optional.of(question);
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
    }

    private DependencyUnavailableException unavailable(RuntimeException cause) {
        return new DependencyUnavailableException("QUESTION_DEPENDENCY_FAILURE",
                "题库读取失败，必须停止本轮发送", cause);
    }
}
