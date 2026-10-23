package com.example.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@TableName("question")
public class Question {
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private String category;
    private Integer difficulty;
    private String content;
    private String answer;
    private LocalDateTime createdAt;
}
