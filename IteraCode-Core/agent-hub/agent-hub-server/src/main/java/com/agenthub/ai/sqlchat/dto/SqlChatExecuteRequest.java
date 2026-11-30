package com.agenthub.ai.sqlchat.dto;

import lombok.Data;

/**
 * ChatSQL SQL 执行请求体。
 *
 * <p>对应前端 {@code executeSql({ datasourceId, sql, maxRows })}。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatExecuteRequest {

    /** 数据源 id，必填 */
    private Long datasourceId;

    /** 待执行的 SQL（必须是通过只读校验的查询） */
    private String sql;

    /** 最大返回行数，默认 500，上限 5000 */
    private Integer maxRows;
}
