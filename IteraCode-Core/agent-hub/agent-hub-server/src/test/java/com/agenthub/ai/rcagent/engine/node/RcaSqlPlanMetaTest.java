package com.agenthub.ai.rcagent.engine.node;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规划结构化要素解析：块内 key: value 生效，块外忽略，`-` 视为未给出。
 */
class RcaSqlPlanMetaTest {

    private static final String PLAN = """
            - **查询目标**：近七天订单量
            - **风险提示**：无

            ===PLAN-META===
            metric: 订单量
            current_start: 2026-10-15
            current_end: 2026-10-21
            base_start: -
            base_end: -
            dimensions: 渠道, 地区
            ===END===
            补充说明不应影响解析
            """;

    @Test
    @DisplayName("解析块内要素，忽略 - 与块外内容")
    void shouldParseMetaBlock() {
        Map<String, String> meta = RcaSqlPlanNode.parsePlanMeta(PLAN);
        assertEquals("订单量", meta.get("metric"));
        assertEquals("2026-10-15", meta.get("current_start"));
        assertEquals("2026-10-21", meta.get("current_end"));
        assertEquals("渠道, 地区", meta.get("dimensions"));
        assertFalse(meta.containsKey("base_start"));
        assertFalse(meta.containsKey("base_end"));
    }

    @Test
    @DisplayName("剥离后剩余纯规划文本，块外尾注保留")
    void shouldStripMetaBlock() {
        String stripped = RcaSqlPlanNode.stripPlanMeta(PLAN);
        assertTrue(stripped.contains("近七天订单量"), stripped);
        assertFalse(stripped.contains("PLAN-META"), stripped);
        assertFalse(stripped.contains("metric:"), stripped);
        assertTrue(stripped.contains("补充说明"), stripped);
    }

    @Test
    @DisplayName("无 meta 块时原样返回，空输入安全")
    void shouldTolerateMissingBlock() {
        assertEquals("- **查询目标**：x", RcaSqlPlanNode.stripPlanMeta("- **查询目标**：x"));
        assertTrue(RcaSqlPlanNode.parsePlanMeta(null).isEmpty());
        assertTrue(RcaSqlPlanNode.parsePlanMeta("无结构化要素").isEmpty());
        assertEquals("", RcaSqlPlanNode.stripPlanMeta(null));
    }
}
