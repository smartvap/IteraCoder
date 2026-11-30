package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.llmwiki.dto.SearchHitVO;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TableSelector} 的纯逻辑单测。
 *
 * <p>钉住 2026-10-09 那次真实故障：全库注入被字母序截断，把要用的
 * {@code sa_db_smtemplate} 切掉，模型只能挑不相干的表并臆造字段。</p>
 *
 * @author ChatSQL
 */
class TableSelectorTest {

    private static SqlChatSchemaVO.Table tbl(String db, String name, boolean hasData, String... cols) {
        SqlChatSchemaVO.Table t = new SqlChatSchemaVO.Table();
        t.setDatabase(db);
        t.setName(name);
        t.setHasData(hasData);
        for (String c : cols) {
            SqlChatSchemaVO.Column col = new SqlChatSchemaVO.Column();
            col.setName(c);
            t.getColumns().add(col);
        }
        return t;
    }

    private static SearchHitVO hit(String title, String content) {
        return new SearchHitVO("参数库/" + title, title, "table", List.of(), content, 1.0, "vector");
    }

    @Test
    void shouldRankWikiMentionedTableFirst() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                tbl("gray", "cs_db_aifamily_devmap", true, "STATUS"),
                tbl("gray", "sa_db_smtemplate", true, "TEMPLATE_TYPE", "INTIME"));
        List<SqlChatSchemaVO.Table> ranked = TableSelector.rank(
                "统计一下短信模板每个月的入库数量",
                "查询短信模板每月入库量",
                List.of(hit("参数库.SA_DB_SMTEMPLATE", "表：SA_DB_SMTEMPLATE 字段：INTIME 受理/入库时间")),
                cands);
        assertEquals("sa_db_smtemplate", ranked.get(0).getName(), "wiki 命中的表必须排第一");
        assertEquals(2, ranked.size(), "排序不能丢表");
    }

    @Test
    void shouldPreferTableWithDataWhenNoOtherSignal() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                tbl("icdpub", "t_ucp_menu", false, "MENUID"),
                tbl("gray", "sa_db_dictgroup", true, "GROUPID"));
        List<SqlChatSchemaVO.Table> ranked = TableSelector.rank("随便看看", "", List.of(), cands);
        assertEquals("sa_db_dictgroup", ranked.get(0).getName(), "无信号时有数据的表优先");
    }

    @Test
    void shouldMatchEnglishTokensFromQuestion() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                tbl("gray", "sa_db_dictgroup", true, "GROUPID"),
                tbl("gray", "product_chart", true, "CHARTNAME", "SUBSYSTEM"));
        List<SqlChatSchemaVO.Table> ranked = TableSelector.rank(
                "统计 product_chart 各子系统的数量", "", List.of(), cands);
        assertEquals("product_chart", ranked.get(0).getName(), "问题里的英文表名要能命中");
    }

    @Test
    void shouldNeverDropTablesAndHandleEmptyInput() {
        List<SqlChatSchemaVO.Table> cands = List.of(
                tbl("gray", "a_table", false, "C1"), tbl("gray", "b_table", true, "C2"));
        assertEquals(2, TableSelector.rank("x", "y", List.of(), cands).size());
        assertEquals(2, TableSelector.rank(null, null, null, cands).size());
        assertTrue(TableSelector.rank("x", "y", List.of(), List.of()).isEmpty());
        assertTrue(TableSelector.rank("x", "y", List.of(), null).isEmpty());
    }

    @Test
    void shouldReportNoSignalWhenNoCandidateHasData() {
        assertTrue(TableSelector.noSignal(List.of(tbl("icdpub", "t_ucp_menu", false, "MENUID"))));
        assertFalse(TableSelector.noSignal(List.of(tbl("gray", "sa_db_dictgroup", true, "GROUPID"))));
        assertTrue(TableSelector.noSignal(List.of()));
    }
}
