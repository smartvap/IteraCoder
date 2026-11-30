package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.llmwiki.client.LlmWikiClient;
import com.agenthub.ai.llmwiki.dto.SearchHitVO;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SqlChatNl2SqlService} 的纯逻辑单测（static 工具 + 模型解析链）。
 *
 * <p>钉住两个用户可见的坑：</p>
 * <ol>
 *   <li>「在下拉里选了模型，系统却用另一个模型跑」——根因是前端下拉曾给 ollama 模型名，
 *       而这里要的是 Spring Bean 名，永远匹配不上 → 每次都静默回退。现在下拉改用
 *       {@code /sqlchat/models} 给的 Bean 名，这条链路必须保证「给了 Bean 名就真的用它」；</li>
 *   <li>「执行报 Catalog 'gray' doesn't exist」——模型爱写
 *       {@code gray.information_schema.tables}，而 MySQL 里三段式 catalog 限定必然报错。</li>
 * </ol>
 *
 * <p>纯逻辑测试：只喂一个假 Map，其余依赖传 null（这些方法不碰它们）。</p>
 *
 * @author ChatSQL
 */
class SqlChatNl2SqlServiceTest {

    /** 可辨认的假模型：toString 即名字 */
    private static ChatModel fake(String name) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return null;
            }

            @Override
            public String toString() {
                return name;
            }
        };
    }

    private static SqlChatNl2SqlService service(String primary, String sqlchatModel, String... beans) {
        Map<String, ChatModel> models = new LinkedHashMap<>();
        for (String b : beans) {
            models.put(b + "ChatModel", fake(b));
        }
        return new SqlChatNl2SqlService(models, null, null, null, null, null,
                primary, sqlchatModel, "", 300, false, "dbschema", 5, 1800, false, 30, 5);
    }

    // ==================== 模型解析链 ====================

    @Test
    void shouldHonorRequestedBeanName() {
        SqlChatNl2SqlService svc = service("qwen35-9b", "sqlchat-nl2sql", "qwen35-9b", "sqlchat-nl2sql", "ornith-9b");
        assertEquals("ornith-9b", svc.resolveModel("ornith-9b").toString(),
                "前端传了合法 Bean 名就必须用它，不能偷偷换掉");
    }

    @Test
    void shouldPreferSqlchatModelOverPrimary() {
        SqlChatNl2SqlService svc = service("qwen35-9b", "sqlchat-nl2sql", "qwen35-9b", "sqlchat-nl2sql");
        assertEquals("sqlchat-nl2sql", svc.resolveModel(null).toString(),
                "未指定模型时应优先用 sqlchat.model（低温度），而不是全局主模型");
    }

    @Test
    void shouldFallBackToPrimaryWhenSqlchatModelIsNotRegistered() {
        SqlChatNl2SqlService svc = service("qwen35-9b", "不存在的条目", "qwen35-9b");
        assertEquals("qwen35-9b", svc.resolveModel(null).toString());
    }

    @Test
    void shouldFallBackForOllamaTagStyleName() {
        // 旧前端下拉给的就是这种 ollama 模型名，永远不会命中 Bean
        SqlChatNl2SqlService svc = service("qwen35-9b", "sqlchat-nl2sql", "qwen35-9b", "sqlchat-nl2sql");
        assertEquals("sqlchat-nl2sql", svc.resolveModel("qwen35-9b:latest").toString());
    }

    @Test
    void shouldUseFirstModelWhenNothingConfigured() {
        SqlChatNl2SqlService svc = service("", "", "only-one");
        assertEquals("only-one", svc.resolveModel(null).toString());
    }

    // ==================== information_schema 的 catalog 前缀纠正 ====================

    @Test
    void shouldStripInvalidCatalogPrefix() {
        String sql = "SELECT COUNT(*) FROM gray.information_schema.tables WHERE table_schema = 'gray'";
        assertEquals(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'gray'",
                SqlChatNl2SqlService.stripInvalidCatalogPrefix(sql));
    }

    @Test
    void shouldStripPrefixCaseInsensitivelyAndWithQuotesAndSpaces() {
        assertEquals(
                "SELECT 1 FROM information_schema.columns",
                SqlChatNl2SqlService.stripInvalidCatalogPrefix("SELECT 1 FROM GRAY . information_schema . columns"));
        // 只删前缀，表名上的反引号保留（那是合法写法）
        assertEquals(
                "SELECT 1 FROM information_schema.`COLUMNS`",
                SqlChatNl2SqlService.stripInvalidCatalogPrefix("SELECT 1 FROM `gray`.INFORMATION_SCHEMA.`COLUMNS`"));
    }

    @Test
    void shouldStripAnyCatalogNotJustMatchingDatabaseName() {
        // 执行边界拿不到库名，且任何标识符加在 information_schema 前都不合法
        assertEquals(
                "SELECT 1 FROM information_schema.tables",
                SqlChatNl2SqlService.stripInvalidCatalogPrefix("SELECT 1 FROM otherdb.information_schema.tables"));
    }

    @Test
    void shouldLeaveOtherQualifiersAlone() {
        // 只动 information_schema 前面那一段，别碰正常的库名限定
        String sql = "SELECT * FROM gray.t_order JOIN gray.information_schema.tables t ON 1=1";
        assertEquals(
                "SELECT * FROM gray.t_order JOIN information_schema.tables t ON 1=1",
                SqlChatNl2SqlService.stripInvalidCatalogPrefix(sql));
    }

    @Test
    void shouldNotTouchUnrelatedSqlOrStringLiterals() {
        String plain = "SELECT COUNT(*) FROM ar_inv_paramdetail";
        assertEquals(plain, SqlChatNl2SqlService.stripInvalidCatalogPrefix(plain));
        // 字符串字面量里的同名文本不能被动
        String literal = "SELECT * FROM t WHERE note = 'gray.information_schema.tables'";
        assertEquals(literal, SqlChatNl2SqlService.stripInvalidCatalogPrefix(literal));
        assertEquals(null, SqlChatNl2SqlService.stripInvalidCatalogPrefix(null));
    }

    // ==================== 多库：限定名的表识别 ====================

    private static SqlChatSchemaVO.Table table(String name) {
        SqlChatSchemaVO.Table t = new SqlChatSchemaVO.Table();
        t.setName(name);
        return t;
    }

    private static SqlChatSchemaVO schemaWith(String... names) {
        SqlChatSchemaVO vo = new SqlChatSchemaVO();
        for (String n : names) {
            vo.getTables().add(table(n));
        }
        return vo;
    }

    @Test
    void shouldTreatQualifiedTableNameAsKnown() {
        SqlChatNl2SqlService svc = service("", "", "m");
        SqlChatSchemaVO schema = schemaWith("sa_db_smtemplate");
        schema.getTables().get(0).setDatabase("gray");
        // 限定名与裸名都应视为已注入，否则跨库 SQL 会被误判并白扣置信度
        assertTrue(svc.unknownTables(Set.of("gray.sa_db_smtemplate"), schema).isEmpty());
        assertTrue(svc.unknownTables(Set.of("sa_db_smtemplate"), schema).isEmpty());
        assertTrue(svc.unknownTables(Set.of("GRAY.SA_DB_SMTEMPLATE"), schema).isEmpty(), "大小写不敏感");
        assertEquals(List.of("gray.other_table"),
                List.copyOf(svc.unknownTables(Set.of("gray.other_table"), schema)));
    }

    // ==================== 截断提示文案：不能撒谎 ====================

    @Test
    void truncationWarningMustNotClaimWikiRankingWhenThereWereNoHits() {
        String noWiki = SqlChatNl2SqlService.truncationWarningMessage(44, false);
        assertFalse(noWiki.contains("已按知识库命中"),
                "知识库 0 命中时还声称「按知识库命中顶到前面」，会让用户误信退化的按表名选择");
        assertTrue(noWiki.contains("按表名顺序"));
        assertTrue(noWiki.contains("44"), "要带上实际注入张数");

        String withWiki = SqlChatNl2SqlService.truncationWarningMessage(40, true);
        assertTrue(withWiki.contains("已按知识库命中"));
        assertFalse(withWiki.contains("按表名顺序"));
    }

    // ==================== 知识库降级必须可见 ====================

    private static SqlChatNl2SqlService serviceWithWiki(LlmWikiClient wikiClient, boolean wikiEnabled) {
        return new SqlChatNl2SqlService(Map.of(), null, null, null, wikiClient, null,
                "", "", "", 300, wikiEnabled, "dbschema", 5, 1800, false, 30, 5);
    }

    @Test
    void shouldDistinguishWikiUnavailableFromTrulyEmpty() {
        LlmWikiClient failing = mock(LlmWikiClient.class);
        when(failing.search(anyString(), any())).thenThrow(new RuntimeException("connection refused"));
        // 服务不可达 ⇒ 必须标记降级：中文提问除 wiki 外没有别的语义信号，选表会退化成按表名取前 N
        assertTrue(serviceWithWiki(failing, true).retrieveWiki("短信模板").degraded());
        // 未启用知识库、或问题为空，都属于「本来就没有信号」，不是故障
        assertFalse(serviceWithWiki(failing, false).retrieveWiki("短信模板").degraded());
        assertFalse(serviceWithWiki(failing, true).retrieveWiki("   ").degraded());

        LlmWikiClient empty = mock(LlmWikiClient.class);
        when(empty.search(anyString(), any())).thenReturn(List.of());
        assertFalse(serviceWithWiki(empty, true).retrieveWiki("短信模板").degraded(),
                "确实没命中只是没补充语义，不能报成服务故障");
    }

    @Test
    void shouldKeepHitsAndNotMarkDegradedWhenWikiWorks() {
        LlmWikiClient ok = mock(LlmWikiClient.class);
        when(ok.search(anyString(), any())).thenReturn(List.of(
                new SearchHitVO("参数库/SA_DB_SMTEMPLATE.md", "参数库.SA_DB_SMTEMPLATE", "table",
                        List.of("参数库"), "12 个字段", 0.032, "bm25")));
        SqlChatNl2SqlService.WikiRetrieval r = serviceWithWiki(ok, true).retrieveWiki("短信模板");
        assertFalse(r.degraded());
        assertEquals(1, r.hits().size());
    }

    // ==================== 两阶段选表：模型输出宽松解析 ====================

    private static SqlChatSchemaVO.Table table(String db, String name) {
        SqlChatSchemaVO.Table t = new SqlChatSchemaVO.Table();
        t.setDatabase(db);
        t.setName(name);
        return t;
    }

    @Test
    void shouldParsePickedTablesLeniently() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                table("gray", "ACCOUNT"), table("gray", "SUBSCRIBER"), table("gray", "AR_INV_INFO537"));
        // 编号 / 列表符号 / 反引号 / 库名前缀 / 大小写差异 / 臆造表名 / NONE 都要正确处理
        String out = "1. gray.ACCOUNT\n- `SUBSCRIBER`\n* ar_inv_info537\nFAKE_TABLE\nNONE";
        List<SqlChatSchemaVO.Table> picked = SqlChatNl2SqlService.parsePickedTables(out, cands, 5);
        assertEquals(3, picked.size());
        assertEquals("ACCOUNT", picked.get(0).getName());
        assertEquals("SUBSCRIBER", picked.get(1).getName());
        assertEquals("AR_INV_INFO537", picked.get(2).getName());
    }

    @Test
    void shouldReturnEmptyWhenModelPicksNothingValid() {
        List<SqlChatSchemaVO.Table> cands = List.of(table("gray", "ACCOUNT"));
        assertTrue(SqlChatNl2SqlService.parsePickedTables("NONE", cands, 5).isEmpty());
        assertTrue(SqlChatNl2SqlService.parsePickedTables("完全不存在的表", cands, 5).isEmpty());
        assertTrue(SqlChatNl2SqlService.parsePickedTables(null, cands, 5).isEmpty());
    }

    @Test
    void shouldRespectMaxPick() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                table("gray", "A"), table("gray", "B"), table("gray", "C"));
        assertEquals(2, SqlChatNl2SqlService.parsePickedTables("A\nB\nC", cands, 2).size());
    }
}
