package com.example.agent.service;

public interface LlmService {
    // 接口仅接收必要分类和题干，不能传入答案、用户标识或聊天记录。
    String polish(String category, String questionContent);
}
