package com.agenthub.ai.reverse.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 【新增 2026-12-01】反编译源码查看响应（GET /jobs/{id}/source）。
 * 行内容不带行号（前端按 startLine 基准自行编号，实现更简单且省流量）；
 * truncated=true 表示本次返回内容被截断（约 1MB 字节或 5000 行上限，
 * 见 ReverseJobService SOURCE_VIEW_* 常量），前端展示截断提示。
 * 原代码：无此 DTO（此前无源码查看功能）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SourceViewResult {

    /** 相对作业 src-decompiled 目录的文件路径（类索引 filePath 原样回显，前端标题展示用） */
    private String path;

    /** 文件总行数（供前端展示"共 N 行"） */
    private long totalLines;

    /** 本次返回内容起始行（1-based，含） */
    private int startLine;

    /** 本次返回内容结束行（1-based，含） */
    private int endLine;

    /** 是否截断（超出 5000 行或约 1MB 上限） */
    private boolean truncated;

    /** 行内容列表（不含行号；第 i 条对应文件第 startLine + i 行） */
    private List<String> lines;
}
