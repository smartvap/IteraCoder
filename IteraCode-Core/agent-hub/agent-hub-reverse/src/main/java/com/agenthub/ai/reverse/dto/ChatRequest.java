package com.agenthub.ai.reverse.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 逆向结构问答请求体。
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@NoArgsConstructor
public class ChatRequest {

    /** 逆向作业 ID */
    private Long jobId;

    /** 用户问题 */
    private String question;

    /**
     * 【新增 2026-11-24】指定对话模型名（spring.ai.models[].name，如 qwen35-9b）。
     * 功能：可选；空/null=用主模型（spring.ai.primary）；指定模型未注册或本地 Ollama
     * 不存在时服务端回退主模型并在回答文案中说明。
     * 原代码：无此字段（此前问答固定用 primary 模型）。
     */
    private String model;
}
