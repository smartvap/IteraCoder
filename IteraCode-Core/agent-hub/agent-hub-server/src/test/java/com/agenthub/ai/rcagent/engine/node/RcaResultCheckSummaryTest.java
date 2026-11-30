package com.agenthub.ai.rcagent.engine.node;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 摘要文案：只有 CHAT 才叫「普通知识问答」；QUERY 空结果不得误标。
 */
class RcaResultCheckSummaryTest {

    private static String summary(String intent, String queryResult, String queryAnswer,
            String answer, String retrievalContext) {
        return RcaResultCheckNode.buildSummary(intent, queryResult, queryAnswer, answer,
                retrievalContext, "");
    }

    @Test
    @DisplayName("QUERY 结果为空 → 标记查询未产出结果，不写知识问答")
    void shouldNotLabelBlankQueryResultAsChat() {
        String text = summary("QUERY", "", "", "", "");
        assertTrue(text.contains("查询未产出结果（意图 QUERY）"), text);
        assertFalse(text.contains("知识问答"), text);
    }

    @Test
    @DisplayName("CHAT 有回答 / 无回答两种文案保持原样")
    void shouldKeepChatBranches() {
        String withAnswer = summary("CHAT", "", "", "字段 X 表示订单金额", "");
        assertTrue(withAnswer.contains("普通知识问答（CHAT）"), withAnswer);
        assertTrue(withAnswer.contains("【回答】"), withAnswer);

        String noAnswer = summary("CHAT", "", "", "", "检索证据片段");
        assertTrue(noAnswer.contains("回答参考（检索证据）"), noAnswer);
    }

    @Test
    @DisplayName("QUERY 成功 / 失败分支文案不变")
    void shouldKeepQueryBranches() {
        String ok = summary("QUERY", "行数：3", "", "", "");
        assertTrue(ok.contains("查询已完成，明细如下"), ok);

        String withAnswer = summary("QUERY", "行数：3", "近七天订单 3 笔", "", "");
        assertTrue(withAnswer.contains("【结论】近七天订单 3 笔"), withAnswer);
        assertTrue(withAnswer.contains("【明细】"), withAnswer);

        String failed = summary("QUERY", "执行失败：数据源不可达", "", "", "");
        assertTrue(failed.contains("查询未能取得有效数据"), failed);
    }

    @Test
    @DisplayName("归因结论追加到摘要尾部")
    void shouldAppendAttribution() {
        String text = RcaResultCheckNode.buildSummary("QUERY", "行数：1", "", "", "", "渠道 A 下滑");
        assertTrue(text.contains("【归因分析】"), text);
        assertTrue(text.contains("渠道 A 下滑"), text);
    }
}
