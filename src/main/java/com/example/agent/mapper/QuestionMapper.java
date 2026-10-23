package com.example.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.agent.entity.Question;
import java.util.List;
import org.apache.ibatis.annotations.Select;

public interface QuestionMapper extends BaseMapper<Question> {
    @Select("SELECT id FROM question ORDER BY id")
    List<Long> selectAllIds();
}
