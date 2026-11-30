package com.agenthub.ai.sqlchat.config;

import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link SqlChatCryptoMigration} 单测：存量旧密钥密文被重加密，且幂等、不阻断。
 */
class SqlChatCryptoMigrationTest {

    private static final String NEW_KEY = "unit-test-new-key";

    /** 用内置默认值构造：keyExplicit=false ⇒ 内部等价于历史默认密钥，可用来造「旧密文」 */
    private static final String BUILT_IN_DEFAULT = "agenthub-sqlchat-default-key";

    private static SqlChatDatasource row(long id, String cipher) {
        SqlChatDatasource ds = new SqlChatDatasource();
        ds.setId(id);
        ds.setPasswordCipher(cipher);
        return ds;
    }

    @Test
    void reencryptsLegacyCipherAndLeavesOthersAlone() {
        SqlChatCryptoService current = new SqlChatCryptoService(NEW_KEY);
        String legacyCipher = new SqlChatCryptoService(BUILT_IN_DEFAULT).encrypt("legacy-pwd");
        String currentCipher = current.encrypt("new-pwd");

        SqlChatDatasource legacyRow = row(1L, legacyCipher);
        SqlChatDatasource currentRow = row(2L, currentCipher);
        SqlChatDatasource brokenRow = row(3L, "garbage-cipher");

        SqlChatDatasourceMapper mapper = mock(SqlChatDatasourceMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(legacyRow, currentRow, brokenRow));

        new SqlChatCryptoMigration(mapper, current).run(null);

        // 旧密文已被当前密钥重新加密并落库
        assertThat(legacyRow.getPasswordCipher()).isNotEqualTo(legacyCipher);
        assertThat(current.decrypt(legacyRow.getPasswordCipher())).isEqualTo("legacy-pwd");
        verify(mapper).updateById(legacyRow);

        // 已是当前密钥的行不动；坏数据不抛也不改
        assertThat(currentRow.getPasswordCipher()).isEqualTo(currentCipher);
        assertThat(brokenRow.getPasswordCipher()).isEqualTo("garbage-cipher");
        verify(mapper, never()).updateById(currentRow);
        verify(mapper, never()).updateById(brokenRow);
    }

    @Test
    void isIdempotentOnSecondRun() {
        SqlChatCryptoService current = new SqlChatCryptoService(NEW_KEY);
        SqlChatDatasource alreadyMigrated = row(1L, current.encrypt("pwd"));

        SqlChatDatasourceMapper mapper = mock(SqlChatDatasourceMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(alreadyMigrated));

        new SqlChatCryptoMigration(mapper, current).run(null);

        verify(mapper, never()).updateById(alreadyMigrated);
    }

    @Test
    void skipsWhenKeyNotExplicit() {
        SqlChatDatasourceMapper mapper = mock(SqlChatDatasourceMapper.class);
        new SqlChatCryptoMigration(mapper, new SqlChatCryptoService(BUILT_IN_DEFAULT)).run(null);
        verifyNoInteractions(mapper);
    }

    @Test
    void toleratesStorageFailure() {
        SqlChatDatasourceMapper mapper = mock(SqlChatDatasourceMapper.class);
        when(mapper.selectList(null)).thenThrow(new RuntimeException("table missing"));
        assertThatCode(() -> new SqlChatCryptoMigration(mapper, new SqlChatCryptoService(NEW_KEY)).run(null))
                .doesNotThrowAnyException();
    }
}
