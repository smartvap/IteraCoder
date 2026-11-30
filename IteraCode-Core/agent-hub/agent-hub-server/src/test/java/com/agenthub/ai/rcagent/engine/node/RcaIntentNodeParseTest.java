package com.agenthub.ai.rcagent.engine.node;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 意图解析：模型把结果包进 ``` 围栏时不得误判为 QUERY。
 */
class RcaIntentNodeParseTest {

    @Test
    @DisplayName("裸输出首行即意图")
    void shouldParsePlainOutput() {
        assertEquals("ATTRIBUTION", RcaIntentNode.parseIntentType("ATTRIBUTION\n异常下降"));
        assertEquals("CHAT", RcaIntentNode.parseIntentType("CHAT\n字段含义"));
        assertEquals("QUERY", RcaIntentNode.parseIntentType("QUERY\n近七天订单量"));
    }

    @Test
    @DisplayName("被 code fence 包裹时跳过围栏行")
    void shouldSkipCodeFence() {
        assertEquals("QUERY", RcaIntentNode.parseIntentType("```text\nQUERY\n近七天订单量\n```"));
        assertEquals("CHAT", RcaIntentNode.parseIntentType("\n```\nCHAT\n```\n"));
        assertEquals("ATTRIBUTION", RcaIntentNode.parseIntentType("```\nATTRIBUTION\n依据…\n```"));
    }

    @Test
    @DisplayName("无法识别或空输出 → 默认 QUERY")
    void shouldDefaultToQuery() {
        assertEquals("QUERY", RcaIntentNode.parseIntentType(""));
        assertEquals("QUERY", RcaIntentNode.parseIntentType("```text\n```"));
        assertEquals("QUERY", RcaIntentNode.parseIntentType("不确定"));
    }
}
