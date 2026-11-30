package com.agenthub.ai.sqlchat.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * ChatSQL SQL 执行结果响应体。
 *
 * <p>与前端 {@code SqlChatApi.ts} 的 {@code ExecuteResult} 对齐。行数据用「二维数组」而不是
 * 「对象数组」承载，避免不同数据源下同名列互相覆盖。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatExecuteVO {

    /** 列名（按查询顺序） */
    private List<String> columns = new ArrayList<>();

    /** 行数据，每行长度与 {@link #columns} 一致 */
    private List<List<Object>> rows = new ArrayList<>();

    /** 返回行数（截断时为 maxRows） */
    private Integer rowCount = 0;

    /** 执行耗时（毫秒） */
    private Long elapsedMs = 0L;

    /** 是否因 maxRows 被截断 */
    private Boolean truncated = false;
}
