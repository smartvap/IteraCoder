package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Agent 工具调用审计。
 * <p>用途：一是详情页展示"这次回答查了什么"，二是服务端据此判断回答是否有证据支撑
 * （无工具调用却给出结构结论 → insufficientEvidence）。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_tool_call")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseToolCall {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    private String toolName;

    private String argsJson;

    /** 返回行数，0 表示空结果（回答必须说明"未查询到"） */
    private Integer resultRows;

    private Integer elapsedMs;

    private Long userId;

    private LocalDateTime createdAt;
}
