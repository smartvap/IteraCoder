package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.dbaccess.model.DbType;
import com.agenthub.ai.dbaccess.model.DsConfig;
import com.agenthub.ai.dbaccess.model.WhitelistRule;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link SqlChatDsRegistrySync} 的纯映射单测（不连库、不落表）。
 *
 * <p>钉住「ChatSQL 数据源 → 治理层注册表」这一步的字段映射：ds_id 派生规则、状态跟随 enabled、
 * OceanBase 归口、jdbcUrl 拼装、以及密码只留 {@code ${ENV}} 引用。这些错了会写脏注册表。</p>
 *
 * @author ChatSQL
 */
class SqlChatDsRegistrySyncTest {

    private static SqlChatDatasource datasource(int id, boolean enabled) {
        SqlChatDatasource ds = new SqlChatDatasource();
        ds.setId((long) id);
        ds.setName("gray-远程OceanBase(111.10.175.134)");
        ds.setType("OCEANBASE");
        ds.setHost("111.10.175.134");
        ds.setPort(2881);
        ds.setDatabaseName("gray");
        ds.setUsername("reader@gray");
        ds.setExtraParams("useSSL=false");
        ds.setEnabled(enabled ? 1 : 0);
        return ds;
    }

    @Test
    void dsIdIsDerivedFromPrimaryKey() {
        assertEquals("sqlchat-3", SqlChatDsRegistrySync.dsIdOf(3L));
        assertEquals("sqlchat-42", SqlChatDsRegistrySync.dsIdOf(42L));
    }

    @Test
    void mapsOceanBaseToGovernanceDbType() {
        assertEquals(DbType.OCEANBASE_MYSQL, SqlChatDsRegistrySync.toDbType("OCEANBASE"));
        // 大小写不敏感
        assertEquals(DbType.OCEANBASE_MYSQL, SqlChatDsRegistrySync.toDbType("oceanbase"));
        assertEquals(DbType.MYSQL, SqlChatDsRegistrySync.toDbType("MYSQL"));
        // 缺失/未知都回落 MYSQL，不能抛
        assertEquals(DbType.MYSQL, SqlChatDsRegistrySync.toDbType(null));
        assertEquals(DbType.MYSQL, SqlChatDsRegistrySync.toDbType("NOPE"));
    }

    @Test
    void manageStateFollowsEnabledFlag() {
        assertEquals(SqlChatDsRegistrySync.MANAGE_STATE_ACTIVE, SqlChatDsRegistrySync.manageStateOf(datasource(3, true)));
        assertEquals(SqlChatDsRegistrySync.MANAGE_STATE_DISABLED, SqlChatDsRegistrySync.manageStateOf(datasource(3, false)));

        SqlChatDatasource nullEnabled = datasource(3, true);
        nullEnabled.setEnabled(null);
        // enabled 缺失按停用处理，不能默认放行成 ACTIVE
        assertEquals(SqlChatDsRegistrySync.MANAGE_STATE_DISABLED, SqlChatDsRegistrySync.manageStateOf(nullEnabled));
    }

    @Test
    void buildsRegistryConfigWithoutAnyCredential() {
        DsConfig cfg = SqlChatDsRegistrySync.toConfig(datasource(3, true), "sqlchat-3", 1);

        assertEquals("sqlchat-3", cfg.getDsId());
        assertEquals("gray-远程OceanBase(111.10.175.134)", cfg.getDsName());
        assertEquals(DbType.OCEANBASE_MYSQL, cfg.getDbType());
        assertEquals("jdbc:mysql://111.10.175.134:2881/gray?useSSL=false", cfg.getJdbcUrl());
        assertEquals("reader@gray", cfg.getReadonlyUser());
        // BR-002：只落 ${ENV} 引用，绝不落密码值；该引用由 SqlChatSecretSource 从智能体库解析
        assertEquals("${SQLCHAT_DS_3_PWD}", cfg.getReadonlyPasswordRef());
        assertEquals("gray", cfg.getSpaceName());
        assertEquals(1, cfg.getStatus());
        assertNotNull(cfg.getWhitelist());
        assertEquals(WhitelistRule.MODE_ALL, cfg.getWhitelist().getMode());
    }
}
