package com.agenthub.ai.reverse.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 作业日志响应：当前阶段无日志文件（流水线 Runner（B-04）接入后读作业工作目录），
 * lines 暂为空列表占位，errorMsg 携带作业最近错误信息。
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class JobLogResponse {

    /** 作业最近错误信息（无则为 null） */
    private String errorMsg;

    /** 日志行（B-04 接入前为空列表占位） */
    private List<String> lines;
}
