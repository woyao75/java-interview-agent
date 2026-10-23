package com.example.agent.entity;

import java.time.LocalDateTime;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class Question {
    private Long id;
    private String category;
    private Integer difficulty;
    private String content;
    private String answer;
    private LocalDateTime createdAt;
}
