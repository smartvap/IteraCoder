package com.agenthub.ai.reverse.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 【新增 2026-11-24】spring.ai 模型清单绑定（reverse 模块只读视图）。
 * 功能：绑定 spring.ai.models[].name 与 spring.ai.primary，供 ReverseAgentService.listModels
 * 以配置为唯一事实来源列出可选模型——排除 Spring AI 自动配置注册的 ollamaChatModel/
 * openAiChatModel 等无关 Bean，以及 primary 经 registerResolvableDependency 注入 Map 时
 * 产生的 toString key 条目（server 模块的 ModelConfigProperties 在 agent-hub-server，
 * reverse 模块不能反向依赖，故自建同前缀只读绑定，字段结构对齐）。
 * 原代码：无此类（listModels 初版从 chatModels keySet 提取名，混入自动配置与依赖注入条目）。
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@Component
@ConfigurationProperties(prefix = "spring.ai")
public class ReverseModelProperties {

    /** 主模型名（与 server ModelConfigProperties.primary 同源配置） */
    private String primary;

    /** 模型清单（与 server ModelConfigProperties.models 同源配置，只关心 name） */
    private List<ModelEntry> models = new ArrayList<>();

    @Data
    public static class ModelEntry {
        /** 模型别名（同时是 ChatModel Bean 名 {name}ChatModel 的 name 部分） */
        private String name;
    }
}
