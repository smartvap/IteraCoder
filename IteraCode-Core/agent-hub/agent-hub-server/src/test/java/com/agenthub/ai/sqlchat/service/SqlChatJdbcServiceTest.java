package com.agenthub.ai.sqlchat.service;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SqlChatJdbcService} 的纯逻辑单测（不连库）。
 *
 * <p>钉住三件在多库场景下容易出错的小事：系统库识别、`库.表` 限定名拼接、
 * 表标识参数解析。它们被选表与校验链路共同依赖，错了会静默选错表。</p>
 *
 * @author ChatSQL
 */
class SqlChatJdbcServiceTest {

    @Test
    void shouldRecognizeSystemSchemasCaseInsensitively() {
        assertTrue(SqlChatJdbcService.isSystemSchema("information_schema"));
        assertTrue(SqlChatJdbcService.isSystemSchema("SYS"));
        assertTrue(SqlChatJdbcService.isSystemSchema("OceanBase"));
        assertFalse(SqlChatJdbcService.isSystemSchema("gray"));
        assertFalse(SqlChatJdbcService.isSystemSchema("ICDPUB"));
    }

    @Test
    void shouldQualifyTableWithDatabase() {
        assertEquals("gray.sa_db_smtemplate", SqlChatJdbcService.qualify("gray", "sa_db_smtemplate"));
        // 已带库名则不重复加
        assertEquals("gray.sa_db_smtemplate", SqlChatJdbcService.qualify("gray", "gray.sa_db_smtemplate"));
        // 库名缺失时原样返回，不能拼出 ".table"
        assertEquals("sa_db_smtemplate", SqlChatJdbcService.qualify(null, "sa_db_smtemplate"));
        assertEquals(null, SqlChatJdbcService.qualify("gray", null));
    }

    @Test
    void shouldParseTableKeysLowercasedAndTrimmed() {
        assertEquals(Set.of("gray.sa_db_smtemplate", "product_chart"),
                SqlChatJdbcService.parseTableKeys(" gray.SA_DB_SMTEMPLATE , product_chart ,, "));
        assertEquals(Set.of(), SqlChatJdbcService.parseTableKeys(null));
        assertEquals(Set.of(), SqlChatJdbcService.parseTableKeys("  "));
    }

    @Test
    void shouldAcceptBothBareAndQualifiedTableKeys() {
        // 旧前端给裸表名，新前端给「库.表」；只认一种就会出现「填了表名却读到 0 张表」
        assertTrue(SqlChatJdbcService.matchesTableKey(Set.of("sa_db_smtemplate"), "gray", "sa_db_smtemplate"));
        assertTrue(SqlChatJdbcService.matchesTableKey(Set.of("gray.sa_db_smtemplate"), "gray", "sa_db_smtemplate"));
        // 集合来自 parseTableKeys（已转小写），大小写差异在入口就被归一化
        assertTrue(SqlChatJdbcService.matchesTableKey(
                SqlChatJdbcService.parseTableKeys("GRAY.SA_DB_SMTEMPLATE"), "gray", "sa_db_smtemplate"));
        assertFalse(SqlChatJdbcService.matchesTableKey(Set.of("product_chart"), "gray", "sa_db_smtemplate"));
        assertTrue(SqlChatJdbcService.matchesTableKey(Set.of(), "gray", "sa_db_smtemplate"), "空集合 = 全要");
    }
}
