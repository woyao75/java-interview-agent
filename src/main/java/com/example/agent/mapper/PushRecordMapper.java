package com.example.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.agent.entity.PushRecord;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface PushRecordMapper extends BaseMapper<PushRecord> {
    @Select("""
            SELECT * FROM push_record
            WHERE app_id = #{appId} AND user_openid = #{userOpenid}
              AND biz_date = #{bizDate}
              AND delivery_status IN ('ACCEPTED', 'SENDING', 'UNKNOWN')
            ORDER BY id DESC LIMIT 1
            """)
    PushRecord selectDailyBlocker(@Param("appId") String appId,
                                 @Param("userOpenid") String userOpenid,
                                 @Param("bizDate") LocalDate bizDate);

    // 边界采用严格大于：恰好满 168 小时的成功记录不再排除。
    @Select("""
            SELECT question_id, updated_at FROM push_record
            WHERE app_id = #{appId} AND user_openid = #{userOpenid}
              AND delivery_status = 'ACCEPTED' AND success = 1
              AND updated_at > #{cutoff}
            """)
    List<PushRecord> selectRecentAccepted(@Param("appId") String appId,
                                        @Param("userOpenid") String userOpenid,
                                        @Param("cutoff") LocalDateTime cutoff);
}
