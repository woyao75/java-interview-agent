package com.example.agent.service;

import com.example.agent.dto.GeneratedQuestion;
import java.util.List;

public interface LlmService {
    // 仅接收近期成功题干用于避重，不能传入用户标识、历史答案或聊天记录。
    GeneratedQuestion generate(List<String> recentQuestions);
}
