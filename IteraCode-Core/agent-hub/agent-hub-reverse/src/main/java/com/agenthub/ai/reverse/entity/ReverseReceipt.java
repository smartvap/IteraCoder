package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 阶段回执：每个阶段执行结束写一条，前端"校验徽章"直接取此数据，禁止前端拼装。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_receipt")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseReceipt {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    /** 见 ReverseStage */
    private String stage;

    /** PASS / WARN / FAIL */
    private String status;

    /** 检查项数 */
    private Integer checks;

    private Integer errors;
    private Integer warnings;

    private BigDecimal seconds;

    /** 明细 JSON（各检查项、证据计数、失败清单等） */
    private String detailJson;

    private LocalDateTime createdAt;
}
