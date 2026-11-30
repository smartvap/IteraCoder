package com.agenthub.ai.reverse.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 【新增 2026-11-24】逆向问答可选模型信息（GET /reverse/models 响应条目）。
 * 功能：列出 server LLMConfig 按 spring.ai.models[] 注册的对话模型，标注主模型与
 * 本地 Ollama 实际可用性（本地未拉取的模型选了会调用失败，前端据此禁用选项）。
 * 原代码：无此 DTO（此前问答固定用 primary 模型，无模型选择能力）。
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReverseModelInfo {

    /** 模型名（spring.ai.models[].name，即 ChatModel Bean 名去掉 ChatModel 后缀） */
    private String name;

    /** 是否主模型（spring.ai.primary 指定；未配置时为注册列表第一个） */
    private boolean primary;

    /**
     * 模型是否可用：Ollama 类型与本地 Ollama /api/tags 实际列表比对（含 :latest 归一化）；
     * 远程类型（dashscope/openai）本地无法比对，恒 true（调用失败由 ask 异常兜底）；
     * Ollama 服务不可达时 Ollama 类型全部 false。
     */
    private boolean available;

    /** 模型文件大小（字节，来自 Ollama /api/tags；远程模型或查询失败为 null） */
    private Long sizeBytes;
}
