package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.base.config.ModelConfigProperties;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SqlChatModelCatalogService} 的判据单测。
 *
 * <p>钉住「不可用的模型不要出现在下拉里」：本机 6 条配置里有 4 条跑不起来
 * （两条没装进 ollama、两条 key 是模板占位符），全列出来等于让用户随机踩空。</p>
 *
 * <p>纯逻辑测试，不起 Spring 上下文（只测 static 判据）。</p>
 *
 * @author ChatSQL
 */
class SqlChatModelCatalogServiceTest {

    private static final Set<String> INSTALLED = Set.of("qwen35-9b:latest");

    private static ModelConfigProperties.ModelConfig cfg(String type, String model) {
        ModelConfigProperties.ModelConfig mc = new ModelConfigProperties.ModelConfig();
        mc.setName("t");
        mc.setType(type);
        mc.setModel(model);
        return mc;
    }

    // ==================== 名字归一化 ====================

    @Test
    void shouldTreatBareNameAsLatest() {
        assertEquals("qwen35-9b:latest", SqlChatModelCatalogService.normalizeOllamaName("qwen35-9b"));
        assertEquals("qwen35-9b:latest", SqlChatModelCatalogService.normalizeOllamaName("qwen35-9b:latest"));
        assertEquals("qwen35-9b:latest", SqlChatModelCatalogService.normalizeOllamaName(" Qwen35-9B "));
        assertEquals("", SqlChatModelCatalogService.normalizeOllamaName(null));
    }

    // ==================== key 判据 ====================

    @Test
    void shouldRejectTooShortKeys() {
        // 本机实测：OPENAI_API_KEY 被设成一个 10 字符的值，LLMConfig 照单全收，
        // 结果一个必然 401 的模型出现在下拉里。短于下限的一律视为没配。
        assertFalse(SqlChatModelCatalogService.keyConfigured("abcdefghij"), "10 字符");
        assertFalse(SqlChatModelCatalogService.keyConfigured("0123456789012345678"), "19 字符");
        assertTrue(SqlChatModelCatalogService.keyConfigured("01234567890123456789"), "刚好 20 字符");
    }

    @Test
    void shouldRejectPlaceholderKeys() {
        assertFalse(SqlChatModelCatalogService.keyConfigured(null));
        assertFalse(SqlChatModelCatalogService.keyConfigured("   "));
        assertFalse(SqlChatModelCatalogService.keyConfigured("${OPENAI_API_KEY}"), "未解析出来的占位符");
        assertFalse(SqlChatModelCatalogService.keyConfigured("sk-your-dashscope-api-key-here"), "模板值");
    }

    @Test
    void shouldAcceptRealKey() {
        assertTrue(SqlChatModelCatalogService.keyConfigured("sk-abcdef1234567890abcdef1234567890"));
    }

    /** 测试用「长度达标」的假 key（下限 20 字符，见 MIN_CLOUD_KEY_LENGTH） */
    private static final String REAL_KEY = "sk-test-1234567890abcdef";

    // ==================== 可用性 ====================

    @Test
    void ollamaShouldRequireInstalledModel() {
        assertTrue(SqlChatModelCatalogService.usable(cfg("ollama", "qwen35-9b"), INSTALLED, null, null));
        assertFalse(SqlChatModelCatalogService.usable(cfg("ollama", "ornith-9b"), INSTALLED, null, null),
                "没装进 ollama 的不能展示");
    }

    @Test
    void dashScopeShouldRequireRealGlobalKey() {
        assertFalse(SqlChatModelCatalogService.usable(cfg("dashscope", "qwen-max"), INSTALLED,
                "sk-your-dashscope-api-key-here", null));
        assertTrue(SqlChatModelCatalogService.usable(cfg("dashscope", "qwen-max"), INSTALLED,
                REAL_KEY, null));
    }

    @Test
    void openAiShouldFallBackToGlobalKey() {
        ModelConfigProperties.ModelConfig noKey = cfg("openai", "gpt-4");
        assertFalse(SqlChatModelCatalogService.usable(noKey, INSTALLED, null, "sk-your-key"));
        assertTrue(SqlChatModelCatalogService.usable(noKey, INSTALLED, null, REAL_KEY));

        ModelConfigProperties.ModelConfig ownKey = cfg("openai", "gpt-4");
        ownKey.setApiKey(REAL_KEY);
        assertTrue(SqlChatModelCatalogService.usable(ownKey, INSTALLED, null, null),
                "条目自带 key 时不应被全局占位符拖累");
    }

    @Test
    void unknownTypeShouldBeHidden() {
        assertFalse(SqlChatModelCatalogService.usable(cfg("gemini", "x"), INSTALLED, REAL_KEY, REAL_KEY));
        assertFalse(SqlChatModelCatalogService.usable(cfg(null, "x"), INSTALLED, REAL_KEY, REAL_KEY));
    }
}
