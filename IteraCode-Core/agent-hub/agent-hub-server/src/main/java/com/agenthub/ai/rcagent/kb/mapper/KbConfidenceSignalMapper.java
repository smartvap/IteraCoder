package com.agenthub.ai.rcagent.kb.mapper;

import com.agenthub.ai.rcagent.kb.entity.KbConfidenceSignal;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * kb_confidence_signal 幂等表 Mapper：靠唯一键 + INSERT IGNORE 做跨进程幂等。
 */
@Mapper
public interface KbConfidenceSignalMapper extends BaseMapper<KbConfidenceSignal> {

    /**
     * 幂等插入。
     *
     * @return 1=首次插入（信号生效）；0=唯一键冲突（重复信号，忽略）
     */
    @Insert("INSERT IGNORE INTO kb_confidence_signal"
            + " (ds_id, object_type, object_id, signal_key, create_time)"
            + " VALUES (#{dsId}, #{objectType}, #{objectId}, #{signalKey}, NOW())")
    int insertIgnore(@Param("dsId") String dsId,
                     @Param("objectType") String objectType,
                     @Param("objectId") Long objectId,
                     @Param("signalKey") String signalKey);
}
