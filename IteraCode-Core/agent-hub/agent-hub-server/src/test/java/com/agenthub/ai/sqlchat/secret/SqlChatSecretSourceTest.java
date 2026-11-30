package com.agenthub.ai.sqlchat.secret;

import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link SqlChatSecretSource} 单测：越界控制与解密链路。
 */
class SqlChatSecretSourceTest {

    private static final String KEY = "unit-test-key";

    private final SqlChatDatasourceMapper mapper = mock(SqlChatDatasourceMapper.class);
    private final SqlChatCryptoService crypto = new SqlChatCryptoService(KEY);

    private SqlChatSecretSource source() {
        return new SqlChatSecretSource(mapper, crypto);
    }

    private SqlChatDatasource row(long id, String plainPassword) {
        SqlChatDatasource ds = new SqlChatDatasource();
        ds.setId(id);
        ds.setPasswordCipher(plainPassword == null ? null : crypto.encrypt(plainPassword));
        return ds;
    }

    @Test
    void ignoresForeignRefNamesWithoutTouchingStorage() {
        SqlChatSecretSource source = source();
        // 治理层自建数据源的引用必须原样交回解析链，不能被本来源截胡
        assertThat(source.resolve("DBACCESS_DS_CRM_PWD")).isEmpty();
        assertThat(source.resolve("SQLCHAT_DS_3")).isEmpty();
        assertThat(source.resolve("SQLCHAT_DS__PWD")).isEmpty();
        assertThat(source.resolve("sqlchat_ds_3_pwd")).isEmpty();
        assertThat(source.resolve(null)).isEmpty();
        verifyNoInteractions(mapper);
    }

    @Test
    void resolvesOwnRefByDecryptingStoredCipher() {
        when(mapper.selectById(3L)).thenReturn(row(3, "p@ss"));
        assertThat(source().resolve("SQLCHAT_DS_3_PWD")).contains("p@ss");
    }

    @Test
    void picksUpNewPasswordWithoutAnyInvalidation() {
        SqlChatDatasource persisted = row(7L, "old-pwd");
        when(mapper.selectById(7L)).thenReturn(persisted);
        SqlChatSecretSource source = source();

        assertThat(source.resolve("SQLCHAT_DS_7_PWD")).contains("old-pwd");
        // 改密码后无需通知任何缓存/重启，下次解析即取到新值
        persisted.setPasswordCipher(crypto.encrypt("new-pwd"));
        assertThat(source.resolve("SQLCHAT_DS_7_PWD")).contains("new-pwd");
    }

    @Test
    void returnsEmptyWhenRowOrCipherMissing() {
        when(mapper.selectById(4L)).thenReturn(null);
        when(mapper.selectById(5L)).thenReturn(row(5, null));
        SqlChatSecretSource source = source();
        assertThat(source.resolve("SQLCHAT_DS_4_PWD")).isEmpty();
        assertThat(source.resolve("SQLCHAT_DS_5_PWD")).isEmpty();
    }

    @Test
    void returnsEmptyWhenCipherCannotBeDecrypted() {
        SqlChatDatasource ds = new SqlChatDatasource();
        ds.setId(6L);
        ds.setPasswordCipher("not-a-valid-base64-cipher");
        when(mapper.selectById(6L)).thenReturn(ds);
        assertThat(source().resolve("SQLCHAT_DS_6_PWD")).isEmpty();
    }

    @Test
    void toleratesOversizedId() {
        assertThat(source().resolve("SQLCHAT_DS_99999999999999999999_PWD")).isEmpty();
        verifyNoInteractions(mapper);
    }
}
