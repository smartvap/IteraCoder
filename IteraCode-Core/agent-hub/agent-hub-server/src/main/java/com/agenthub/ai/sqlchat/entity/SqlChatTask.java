package com.agenthub.ai.sqlchat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * ChatSQL 问答任务实体（一条 = 一轮「提问 → 生成 SQL」）。
 *
 * <p>为什么要有这张表：生成过程的全部状态原本只活在前端 localStorage 里，刷新/重开页面即丢失，
 * 且后端断开即中止。落库之后，页面重开可以从「内存中的在跑任务」或「库里的历史任务」恢复，
 * 不再依赖浏览器内存。</p>
 *
 * <p>对应表 {@code sqlchat_task}，由 {@code SqlChatSchemaInitializer} 启动时创建。</p>
 *
 * @author ChatSQL
 */
@Data
@TableName("sqlchat_task")
public class SqlChatTask {

    /** 任务 id：由前端生成并持久化，刷新后仍用同一个 id 续接，故非自增 */
    @TableId(type = IdType.INPUT)
    private String taskId;

    /** 前端会话 id（同一对话下的多轮任务共享） */
    private String sessionId;

    /** 数据源 id */
    private Long datasourceId;

    /** 用户提问原文（重新生成时复用） */
    private String question;

    /** 注入知识库的表名（逗号分隔），为空表示注入全库 */
    private String tables;

    /** 模型 Bean 名 */
    private String model;

    /** 任务状态：running / done / error */
    private String status;

    /** SSE 事件 JSON 数组，用于重放（续接时把历史事件原样推一遍） */
    private String events;

    /** 创建时间 */
    private Date createTime;

    /** 更新时间 */
    private Date updateTime;
}
