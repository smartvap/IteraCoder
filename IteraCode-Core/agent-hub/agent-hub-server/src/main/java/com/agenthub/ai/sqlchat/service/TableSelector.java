package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.llmwiki.dto.SearchHitVO;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从候选表里按提问挑出要注入哪些表（纯函数、无状态）。
 *
 * <p>为什么需要它：候选表可能上千张，而 prompt 的表结构预算只有
 * {@link SqlChatNl2SqlService} 的 {@code SCHEMA_TEXT_MAX_CHARS}（约 40 张表）。不排序地截断会把
 * 真正要用的表切掉——实测问「短信模板每月入库量」时 {@code sa_db_smtemplate} 被字母序截断切掉，
 * 模型只能在一堆不相干的 {@code cs_db_*} 里挑一张并臆造字段，执行报
 * {@code Unknown column 'CREATEDATE'}。</p>
 *
 * <p>信号来源：中文提问与英文表名之间唯一的桥是 llm-wiki（其文档正文含
 * {@code 表：SA_DB_SMTEMPLATE}）；词元重叠只对问题里的英文（{@code SMS}、{@code product_chart}）
 * 有效，作兜底；「有数据」先验用来把只有表结构的空壳库排到后面。</p>
 *
 * <p>返回列表与入参等长（绝不丢表），截断交给调用方按字符预算做。</p>
 *
 * @author ChatSQL
 */
final class TableSelector {

    /** wiki 命中正文（含该表名）的加分 */
    private static final double WIKI_HIT = 3.0;
    /** 词元重叠每个词的加分 */
    private static final double TOKEN_HIT = 1.0;
    /** 词元重叠加分上限（命中数） */
    private static final int TOKEN_HIT_CAP = 2;
    private static final double HAS_DATA = 0.5;
    private static final double NO_DATA = -0.5;
    private static final int MIN_TOKEN_LEN = 3;

    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "from", "select", "table", "where", "group", "order", "count", "sum");

    private TableSelector() {
    }

    /**
     * 按相关性排序候选表。
     *
     * @param question  用户原始提问
     * @param intent    意图摘要（可为空）
     * @param wikiHits  知识库命中（可为空）
     * @param candidates 候选表（可为空）
     * @return 排序后的表；入参为空时返回空列表
     */
    static List<SqlChatSchemaVO.Table> rank(String question, String intent,
                                            List<SearchHitVO> wikiHits,
                                            List<SqlChatSchemaVO.Table> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String wikiText = wikiText(wikiHits);
        Set<String> questionTokens = tokens(
                (question == null ? "" : question) + " " + (intent == null ? "" : intent));

        Map<SqlChatSchemaVO.Table, Double> scores = new LinkedHashMap<>();
        for (SqlChatSchemaVO.Table t : candidates) {
            scores.put(t, score(t, wikiText, questionTokens));
        }
        List<SqlChatSchemaVO.Table> ordered = new ArrayList<>(candidates);
        // 稳定排序：同分保持原序（候选表来自 information_schema，顺序稳定）
        ordered.sort(Comparator.comparingDouble((SqlChatSchemaVO.Table t) -> scores.get(t)).reversed());
        return ordered;
    }

    /** 候选表里是否有任何一张「有数据」的表；没有则说明选库/检索毫无信号，调用方应给出提示。 */
    static boolean noSignal(List<SqlChatSchemaVO.Table> candidates) {
        return candidates == null || candidates.stream().noneMatch(t -> Boolean.TRUE.equals(t.getHasData()));
    }

    private static double score(SqlChatSchemaVO.Table t, String wikiText, Set<String> questionTokens) {
        double s = 0;
        String qualified = SqlChatJdbcService.qualify(t.getDatabase(), t.getName());
        if (qualified == null) {
            return NO_DATA;
        }
        qualified = qualified.toLowerCase(Locale.ROOT);
        if (!wikiText.isEmpty() && (wikiText.contains(qualified)
                || (t.getName() != null && wikiText.contains(t.getName().toLowerCase(Locale.ROOT))))) {
            s += WIKI_HIT;
        }
        Set<String> tableTokens = tokens(qualified);
        for (SqlChatSchemaVO.Column c : t.getColumns()) {
            tableTokens.addAll(tokens(c.getName()));
        }
        tableTokens.retainAll(questionTokens);
        s += TOKEN_HIT * Math.min(TOKEN_HIT_CAP, tableTokens.size());
        s += Boolean.TRUE.equals(t.getHasData()) ? HAS_DATA : NO_DATA;
        return s;
    }

    private static String wikiText(List<SearchHitVO> hits) {
        if (hits == null || hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (SearchHitVO h : hits) {
            if (h.title() != null) {
                sb.append(h.title()).append('\n');
            }
            if (h.path() != null) {
                sb.append(h.path()).append('\n');
            }
            if (h.content() != null) {
                sb.append(h.content()).append('\n');
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /** 按非字母数字切分，小写、去停用词、去短词；中文不会切出词元（中文信号只来自 wiki 命中） */
    private static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() >= MIN_TOKEN_LEN && !STOP_WORDS.contains(raw)) {
                out.add(raw);
            }
        }
        return out;
    }
}
