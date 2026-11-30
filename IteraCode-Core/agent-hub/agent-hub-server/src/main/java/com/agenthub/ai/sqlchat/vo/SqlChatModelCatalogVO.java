package com.agenthub.ai.sqlchat.vo;

import lombok.Data;

import java.util.List;

/**
 * ChatSQL 可用模型目录。
 *
 * <p>为什么不让前端直接用 {@code /chat2/models}：那个接口搬的是 Ollama {@code /api/tags}，
 * 返回的是 **ollama 模型名**（如 {@code qwen35-9b:latest}），而 {@code /sqlchat/stream} 的
 * {@code model} 参数要的是 **Spring Bean 名**（{@code spring.ai.models[].name}）。
 * 两者永远匹配不上 → 用户选什么都被静默换回默认模型，且列表里还混着 embedding 模型
 * （{@code qwen3-embedding:0.6b}）根本不能做对话。</p>
 *
 * <p>所以本接口直接输出配置里的模型条目，前端下拉的 value 用 {@code name}，
 * 选了什么就真的用什么。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatModelCatalogVO {

    /** 未显式选择时使用的模型 Bean 名（{@code sqlchat.model}，未配置则回退 {@code spring.ai.primary}） */
    private String defaultModel;

    /** 可选的对话模型（均来自 {@code spring.ai.models}，天然不含 embedding 模型） */
    private List<ModelItem> models;

    /** 单个模型条目 */
    @Data
    public static class ModelItem {

        /** Bean 名，也是 {@code /sqlchat/stream?model=} 要传的值 */
        private String name;

        /** 底层模型名（ollama tag / 云端模型名） */
        private String model;

        /** ollama / dashscope / openai */
        private String type;

        /** 温度，供前端展示（ChatSQL 需要低温度，见 sqlchat.model 注释） */
        private double temperature;
    }
}
