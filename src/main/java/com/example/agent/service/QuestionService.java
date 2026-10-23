package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.GeneratedQuestion;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.entity.Question;
import com.example.agent.repository.QuestionRepository;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class QuestionService {
    private final QuestionRepository questions;
    private final QuestionHistoryService history;
    private final LlmService llm;
    private final Clock clock;
    private final PushProperties properties;

    public QuestionService(QuestionRepository questions, QuestionHistoryService history, LlmService llm,
                           Clock clock, PushProperties properties) {
        this.questions = questions;
        this.history = history;
        this.llm = llm;
        this.clock = clock;
        this.properties = properties;
    }

    public Optional<Question> generateForUser(String userOpenid) {
        // 先检查 Redis 历史；依赖故障时不调用模型、不发送。
        Set<Long> recentIds = history.recentQuestionIds(userOpenid);
        List<String> recent = recentContents(recentIds);
        GeneratedQuestion generated = llm.generate(recent);
        String normalized = normalize(generated.content());
        if (recent.stream().map(QuestionService::normalize).anyMatch(normalized::equals)) {
            log.warn("模型出题失败 reason=LLM_DUPLICATE_QUESTION");
            return Optional.empty();
        }
        Question question = entity(generated);
        // 生成后留档，发送前写入失败则绝不调用 QQ。不跨 HTTP 持有存储事务。
        try {
            if (questions.insert(question) != 1 || question.getId() == null) {
                throw new IllegalStateException("生成题目未成功留档");
            }
        } catch (RuntimeException ex) {
            throw unavailable("QUESTION_ARCHIVE_FAILED", ex);
        }
        return Optional.of(question);
    }

    public QuestionPreview generatePreview() {
        // 预览也实时出题，但不写归档、不修改成功历史或每日状态。
        return QuestionPreview.from(entity(llm.generate(List.of())));
    }

    private List<String> recentContents(Set<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        try {
            List<Question> archived = Objects.requireNonNull(questions.selectBatchIds(ids));
            Set<Long> found = archived.stream().map(Question::getId).collect(java.util.stream.Collectors.toSet());
            if (!found.equals(ids)) {
                throw new IllegalStateException("成功历史的题目留档缺失");
            }
            return archived.stream().map(Question::getContent).map(content -> {
                if (content == null || content.isBlank()) {
                    throw new IllegalStateException("成功历史的题干无效");
                }
                return content;
            }).sorted().toList();
        } catch (RuntimeException ex) {
            throw unavailable("QUESTION_HISTORY_READ_FAILED", ex);
        }
    }

    private Question entity(GeneratedQuestion generated) {
        Question question = new Question();
        question.setCategory(generated.category());
        question.setDifficulty(generated.difficulty());
        question.setContent(generated.content());
        question.setAnswer(generated.answer());
        question.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), properties.zoneId()));
        return question;
    }

    private static String normalize(String text) {
        // 去除空白与标点、统一全半角和英文大小写。语义近似仍依赖模型，不能承诺绝不重题。
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Z}\\s\\p{P}]+", "");
    }

    private DependencyUnavailableException unavailable(String code, RuntimeException cause) {
        return new DependencyUnavailableException(code, "生成题目留档或历史读取失败，停止本轮发送", cause);
    }
}
