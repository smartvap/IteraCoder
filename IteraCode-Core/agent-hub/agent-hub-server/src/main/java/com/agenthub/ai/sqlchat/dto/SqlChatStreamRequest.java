package com.agenthub.ai.sqlchat.dto;

import lombok.Data;

/**
 * ChatSQL 自然语言 → SQL 的 SSE 建连参数。
 *
 * <p>对应前端 {@code buildStreamUrl()} 拼出的查询串：
 * {@code /api/v1/sqlchat/stream?datasourceId=&question=&sessionId=&model=&autoExecute=&tables=}</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatStreamRequest {

    /**
     * 任务 id，必填。
     *
     * <p>由前端生成并持久化：同一个 id 再次建连 = 续接（重放已有事件 + 继续收实时事件），
     * 而不是新起一次生成。这是「刷新页面不丢任务」的关键。</p>
     */
    private String taskId;

    /** 数据源 id，必填 */
    private Long datasourceId;

    /** 用户自然语言提问，必填 */
    private String question;

    /** 前端会话 id，仅用于日志串联（本轮不做多轮上下文注入） */
    private String sessionId;

    /** 前端选择的模型 Bean 名，为空时用主模型 */
    private String model;

    /**
     * 是否自动执行。
     * <p>本轮由前端控制「是否弹确认框」，后端不做自动执行，仅接收该参数用于日志。</p>
     */
    private Boolean autoExecute;

    /** 注入知识库的表名（逗号分隔），为空表示注入全库 */
    private String tables;

    /** 注入的库（逗号分隔），为空表示该数据源下的全部库 */
    private String databases;
}
