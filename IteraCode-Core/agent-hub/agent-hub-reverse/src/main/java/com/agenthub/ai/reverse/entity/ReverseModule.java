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
 * LLM 模块编排分析结果：每个模块（按类索引 module 分组）的职责描述与关键类。
 * <p>由 {@code ReverseAnalysisService} 在作业开启 llmAnalyze 时写入，
 * 供 Agent 工具 reverse_module_analysis 查询回答「系统分几个模块/各模块职责」类问题。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-30
 */
@TableName("tb_reverse_module")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseModule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    /** 模块名（= 类索引 module，部署包/顶层包名） */
    private String moduleName;

    /** 模块职责一句话描述（LLM 生成） */
    private String description;

    /** 关键类 fqn 列表（JSON 数组字符串，LLM 从代表类中挑选） */
    private String keyClasses;

    private LocalDateTime createdAt;
}
