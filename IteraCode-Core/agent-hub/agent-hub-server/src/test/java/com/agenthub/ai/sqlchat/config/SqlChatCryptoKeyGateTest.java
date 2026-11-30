package com.agenthub.ai.sqlchat.config;

import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SqlChatCryptoKeyGate} 单测：密钥未显式配置必须拒绝启动。
 */
class SqlChatCryptoKeyGateTest {

    /** 与 SqlChatCryptoService.LEGACY_DEFAULT_KEY 同值（跨包不可见，故写字面量） */
    private static final String BUILT_IN_DEFAULT = "agenthub-sqlchat-default-key";

    private SqlChatCryptoKeyGate gate(String configuredKey) {
        return new SqlChatCryptoKeyGate(new SqlChatCryptoService(configuredKey));
    }

    @Test
    void refusesStartupWhenKeyIsBlank() {
        assertThatThrownBy(() -> gate("").run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sqlchat.crypto-key");
        assertThatThrownBy(() -> gate("   ").run(null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> gate(null).run(null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesStartupWhenKeyIsBuiltInDefault() {
        // 内置默认值是公开字符串，它保护不了「等于全区数据源密码」的密文
        assertThatThrownBy(() -> gate(BUILT_IN_DEFAULT).run(null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void passesAndSelfChecksWhenKeyExplicit() {
        assertThatCode(() -> gate("some-explicit-key").run(null)).doesNotThrowAnyException();
    }
}
