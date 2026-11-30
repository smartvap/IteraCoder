package com.agenthub.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;

import java.net.HttpURLConnection;
import java.net.URL;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ollama 集成测试。
 * <p>仅在本地 Ollama（localhost:11434）可访问时执行；不可达时自动跳过，
 * 避免在无 Ollama 的 CI/构建环境中断构建。</p>
 */
class OllamaChatTest {

    private static final Logger log = LoggerFactory.getLogger(OllamaChatTest.class);

    /** 检查本地 Ollama 是否可访问 */
    static boolean ollamaAvailable() {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL("http://localhost:11434/api/tags").openConnection();
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(2000);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            conn.disconnect();
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    @EnabledIf("ollamaAvailable")
    void testOllamaDirectApi() {
        OllamaApi api = OllamaApi.builder()
                .baseUrl("http://localhost:11434")
                .build();

        OllamaChatOptions options = OllamaChatOptions.builder()
                .model("gemma4-12b-local")
                .temperature(0.7)
                .build();

        OllamaChatModel model = OllamaChatModel.builder()
                .ollamaApi(api)
                .defaultOptions(options)
                .build();

        ChatClient chatClient = ChatClient.builder(model).build();

        String response = chatClient.prompt()
                .user("请用一句话介绍你自己")
                .call()
                .content();

        log.info("Ollama 响应: {}", response);
        assertThat(response).isNotEmpty();
    }

    @Test
    @EnabledIf("ollamaAvailable")
    void testOllamaConnection() {
        OllamaApi api = OllamaApi.builder()
                .baseUrl("http://localhost:11434")
                .build();

        OllamaChatModel model = OllamaChatModel.builder()
                .ollamaApi(api)
                .defaultOptions(OllamaChatOptions.builder()
                        .model("gemma4-12b-local")
                        .build())
                .build();

        ChatClient chatClient = ChatClient.builder(model).build();

        String result = chatClient.prompt()
                .user("Say 'Hello, Ollama!' and nothing else")
                .call()
                .content();

        log.info("Ollama 连接测试结果: {}", result);
        assertThat(result).isNotEmpty();
    }
}
