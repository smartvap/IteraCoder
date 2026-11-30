package com.agenthub.ai.reverse.dto;

import com.agenthub.ai.reverse.entity.ReverseToolCall;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 逆向问答结果。
 * <p>供 API 层（controller）直接返回：content 为模型中文回答；toolCalls 为本轮实际发生的
 * 工具调用记录（与 tb_reverse_tool_call 表内容一致）；insufficientEvidence=true 表示本轮
 * 一次工具都没调用，回答缺证据支撑，前端需提示「回答未基于查询结果」。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseChatResult {

    /** 模型最终中文回答（异常时为友好错误文案） */
    private String content;

    /** 本轮实际发生的工具调用记录（复用既有 entity ReverseToolCall） */
    private List<ReverseToolCall> toolCalls;

    /** 本轮无任何工具调用时为 true，回答缺乏数据支撑 */
    private boolean insufficientEvidence;

    /**
     * 【新增 2026-11-24】本轮实际使用的模型名（spring.ai.models[].name）。
     * 功能：前端回显回答所用模型；指定模型被回退时与请求的 model 不同。
     * 原代码：无此字段（此前固定 primary 模型，无需回显）。
     */
    private String model;
}
