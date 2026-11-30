package com.agenthub.ai.sqlchat.service;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SqlChatSqlValidator} 单元测试。
 *
 * <p>只读校验是「模型生成的 SQL 交给用户执行」前的安全边界，这里把通过 / 拒绝两侧的关键用例钉住。</p>
 *
 * <p>纯逻辑测试，不起 Spring 上下文。</p>
 *
 * @author ChatSQL
 */
class SqlChatSqlValidatorTest {

    private final SqlChatSqlValidator validator = new SqlChatSqlValidator();

    // ==================== 放行 ====================

    @Test
    void shouldAcceptSimpleSelect() {
        SqlChatSqlValidator.Result r = validator.validate("SELECT id, name FROM t_order WHERE id > 10");
        assertTrue(r.readOnly(), "普通 SELECT 应放行，实际拒绝原因: " + r.reason());
        assertEquals(Set.of("t_order"), r.tables());
    }

    @Test
    void shouldAcceptWithClause() {
        SqlChatSqlValidator.Result r = validator.validate(
                "WITH recent AS (SELECT * FROM t_order) SELECT count(*) FROM recent");
        assertTrue(r.readOnly(), "WITH ... SELECT 应放行，实际拒绝原因: " + r.reason());
    }

    @Test
    void shouldAcceptJoinAndStripSchemaPrefix() {
        SqlChatSqlValidator.Result r = validator.validate(
                "SELECT o.id FROM ai_server.t_order o JOIN t_user u ON o.uid = u.id");
        assertTrue(r.readOnly());
        assertEquals(Set.of("t_order", "t_user"), r.tables());
    }

    @Test
    void shouldNotFlagKeywordInsideStringLiteral() {
        SqlChatSqlValidator.Result r = validator.validate("SELECT 'delete from t' AS tip FROM t_order");
        assertTrue(r.readOnly(), "字符串字面量里的关键字不应误报，实际: " + r.reason());
    }

    @Test
    void shouldNotFlagKeywordInsideComment() {
        SqlChatSqlValidator.Result r = validator.validate(
                "SELECT id FROM t_order -- DELETE FROM t_order\nWHERE id = 1");
        assertTrue(r.readOnly(), "注释里的关键字不应误报，实际: " + r.reason());
    }

    @Test
    void shouldNotFlagColumnNamesContainingKeyword() {
        // update_time / delete_flag 里的 update/delete 后面跟的是下划线（属于 \w），词边界不应命中
        SqlChatSqlValidator.Result r = validator.validate(
                "SELECT update_time, delete_flag FROM t_order");
        assertTrue(r.readOnly(), "列名包含关键字不应误报，实际: " + r.reason());
    }

    // ==================== 拒绝 ====================

    @Test
    void shouldRejectDelete() {
        SqlChatSqlValidator.Result r = validator.validate("DELETE FROM t_order WHERE id = 1");
        assertFalse(r.readOnly(), "DELETE 必须被拒绝");
    }

    @Test
    void shouldRejectUpdate() {
        assertFalse(validator.validate("UPDATE t_order SET amount = 0").readOnly());
    }

    @Test
    void shouldRejectMultiStatement() {
        SqlChatSqlValidator.Result r = validator.validate("SELECT 1; DROP TABLE t_order");
        assertFalse(r.readOnly(), "多语句拼接必须被拒绝");
        assertTrue(r.reason().contains("单条"), "拒绝原因应说明是多语句: " + r.reason());
    }

    @Test
    void shouldRejectSelectIntoOutfile() {
        assertFalse(validator.validate("SELECT * FROM t_order INTO OUTFILE '/tmp/a.csv'").readOnly());
    }

    @Test
    void shouldRejectEmpty() {
        assertFalse(validator.validate("   ").readOnly());
        assertFalse(validator.validate(null).readOnly());
    }

    @Test
    void shouldRejectNonSelectStatement() {
        // 即使不含黑名单关键字，非 SELECT 语句也应被语法树类型检查拦下
        assertFalse(validator.validate("SHOW TABLES").readOnly());
    }

    @Test
    void shouldRejectDegenerateRepetition() {
        // 实测 qwen35-9b 在 temperature=0.7 下会把这一段重复到 73KB 才被 max-tokens 截断。
        // 这类串必须挡在「交给用户执行」之前。
        String degenerate = "SELECT TABLE_NAME, TABLE_ROWS FROM (".repeat(300);
        assertTrue(degenerate.length() > SqlChatSqlValidator.MAX_SQL_CHARS);
        SqlChatSqlValidator.Result r = validator.validate(degenerate);
        assertFalse(r.readOnly());
        assertTrue(r.reason().contains("过长"), "拒绝原因应说明是长度问题: " + r.reason());
    }

    @Test
    void shouldAcceptLongButLegitimateInList() {
        // 上限不能误伤合法的大 IN 列表
        StringBuilder sb = new StringBuilder("SELECT id FROM t_order WHERE id IN (");
        for (int i = 0; i < 900; i++) {
            sb.append(i).append(',');
        }
        sb.append("1)");
        assertTrue(sb.length() < SqlChatSqlValidator.MAX_SQL_CHARS);
        assertTrue(validator.validate(sb.toString()).readOnly(), "合法的大 IN 列表不应被长度上限拦下");
    }

    // ==================== 辅助逻辑 ====================

    @Test
    void stripShouldKeepQuotedIdentifiers() {
        String stripped = SqlChatSqlValidator.stripLiteralsAndComments("SELECT `update` FROM `t_order`");
        assertTrue(stripped.contains("`update`"), "反引号标识符内容应保留: " + stripped);
    }
}
