package com.agenthub.ai.dbaccess.registry;

import com.agenthub.ai.dbaccess.exception.DbAccessErrorCode;
import com.agenthub.ai.dbaccess.exception.DbAccessException;
import com.agenthub.ai.dbaccess.secret.SecretSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EnvPlaceholderResolver 引用解析测试（凭据脱敏、缺失即失败、可插拔来源兜底）。
 */
class EnvPlaceholderResolverTest {

    private final Environment environment = mock(Environment.class);

    private EnvPlaceholderResolver resolver() {
        return new EnvPlaceholderResolver(environment, List.of());
    }

    private EnvPlaceholderResolver resolver(SecretSource... sources) {
        return new EnvPlaceholderResolver(environment, List.of(sources));
    }

    @Test
    @DisplayName("合法 ${ENV} 引用解析出环境变量值（仅进程内使用）")
    void should_resolve_when_validRef() {
        when(environment.getProperty("DBACCESS_TEST_PWD")).thenReturn("dummy-pwd");
        EnvPlaceholderResolver resolver = resolver();
        assertThat(resolver.resolvePasswordRef("${DBACCESS_TEST_PWD}")).isEqualTo("dummy-pwd");
    }

    @Test
    @DisplayName("环境变量缺失抛 DS_NOT_READY 且 message 不含变量名")
    void should_throwNotReady_when_envMissing() {
        when(environment.getProperty("DBACCESS_MISSING_PWD")).thenReturn(null);
        EnvPlaceholderResolver resolver = resolver();
        assertThatThrownBy(() -> resolver.resolvePasswordRef("${DBACCESS_MISSING_PWD}"))
                .isInstanceOf(DbAccessException.class)
                .satisfies(e -> {
                    DbAccessException ex = (DbAccessException) e;
                    assertThat(ex.getCode()).isEqualTo(DbAccessErrorCode.DS_NOT_READY.getCode());
                    assertThat(ex.getMessage()).doesNotContain("DBACCESS_MISSING_PWD");
                });
    }

    @Test
    @DisplayName("明文/非 ${ENV} 引用抛 PARAM_INVALID")
    void should_reject_when_notRef() {
        when(environment.getProperty("X")).thenReturn(null);
        EnvPlaceholderResolver resolver = resolver();
        assertThatThrownBy(() -> resolver.resolvePasswordRef("clear-text-pwd"))
                .isInstanceOf(DbAccessException.class)
                .satisfies(e -> assertThat(((DbAccessException) e).getCode())
                        .isEqualTo(DbAccessErrorCode.PARAM_INVALID.getCode()));
        assertThatThrownBy(() -> resolver.resolvePasswordRef(null))
                .isInstanceOf(DbAccessException.class)
                .satisfies(e -> assertThat(((DbAccessException) e).getCode())
                        .isEqualTo(DbAccessErrorCode.DS_NOT_READY.getCode()));
        assertThatThrownBy(() -> resolver.resolvePasswordRef("  "))
                .isInstanceOf(DbAccessException.class);
    }

    @Test
    @DisplayName("resolveAll 替换文本内多个占位")
    void should_resolveAll_when_placeholders() {
        when(environment.getProperty("HOST")).thenReturn("localhost");
        when(environment.getProperty("DB")).thenReturn("testdb");
        EnvPlaceholderResolver resolver = resolver();
        String url = resolver.resolveAll("jdbc:mysql://${HOST}:3306/${DB}");
        assertThat(url).isEqualTo("jdbc:mysql://localhost:3306/testdb");
    }

    @Test
    @DisplayName("环境变量缺失时回落可插拔来源，且不查系统环境变量以外的旁路")
    void should_fallBackToSecretSource_when_envMissing() {
        when(environment.getProperty("SQLCHAT_DS_3_PWD")).thenReturn(null);
        SecretSource source = refName -> "SQLCHAT_DS_3_PWD".equals(refName)
                ? Optional.of("from-db")
                : Optional.empty();
        EnvPlaceholderResolver resolver = resolver(source);
        assertThat(resolver.resolvePasswordRef("${SQLCHAT_DS_3_PWD}")).isEqualTo("from-db");
    }

    @Test
    @DisplayName("环境变量存在时优先于可插拔来源（既有语义不变）")
    void should_preferEnvOverSecretSource() {
        when(environment.getProperty("SQLCHAT_DS_3_PWD")).thenReturn("from-env");
        SecretSource source = mock(SecretSource.class);
        when(source.resolve("SQLCHAT_DS_3_PWD")).thenReturn(Optional.of("from-db"));
        EnvPlaceholderResolver resolver = resolver(source);
        assertThat(resolver.resolvePasswordRef("${SQLCHAT_DS_3_PWD}")).isEqualTo("from-env");
        verify(source, never()).resolve("SQLCHAT_DS_3_PWD");
    }

    @Test
    @DisplayName("来源抛异常按未命中处理，错误分类保持 DS_NOT_READY")
    void should_treatSourceFailureAsMiss() {
        when(environment.getProperty("SQLCHAT_DS_9_PWD")).thenReturn(null);
        SecretSource broken = refName -> {
            throw new IllegalStateException("boom");
        };
        SecretSource good = refName -> Optional.of("ok");
        EnvPlaceholderResolver resolver = resolver(broken, good);
        // 前一个来源炸了，后一个仍有机会
        assertThat(resolver.resolvePasswordRef("${SQLCHAT_DS_9_PWD}")).isEqualTo("ok");

        EnvPlaceholderResolver onlyBroken = resolver(broken);
        assertThatThrownBy(() -> onlyBroken.resolvePasswordRef("${SQLCHAT_DS_9_PWD}"))
                .isInstanceOf(DbAccessException.class)
                .satisfies(e -> assertThat(((DbAccessException) e).getCode())
                        .isEqualTo(DbAccessErrorCode.DS_NOT_READY.getCode()));
    }
}
