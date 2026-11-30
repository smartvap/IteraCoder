package com.agenthub.ai.sqlchat.vo;

import lombok.Data;

import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * ChatSQL 问答任务视图对象。
 *
 * <p>前端靠它重建整段对话：{@code events} 是 SSE 事件原样数组，前端用与实时流完全相同的
 * 逻辑重放一遍即可得到卡片状态，不需要服务端再算一份快照。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatTaskVO {

    /** 任务 id */
    private String taskId;

    /** 会话 id */
    private String sessionId;

    /** 数据源 id */
    private Long datasourceId;

    /** 用户提问 */
    private String question;

    /** 注入表名（逗号分隔） */
    private String tables;

    /** 模型 Bean 名 */
    private String model;

    /** running / done / error */
    private String status;

    /** SSE 事件数组 */
    private List<Map<String, Object>> events;

    /** 创建时间 */
    private Date createTime;
}
