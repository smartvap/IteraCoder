package com.agenthub.ai.rcagent.kb.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 置信度信号幂等记录（kb_confidence_signal）：同 (ds_id, object_type, object_id, signal_key) 只生效一次。
 */
@Data
@TableName(value = "kb_confidence_signal")
public class KbConfidenceSignal {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String dsId;

    private String objectType;

    private Long objectId;

    private String signalKey;

    private Date createTime;
}
