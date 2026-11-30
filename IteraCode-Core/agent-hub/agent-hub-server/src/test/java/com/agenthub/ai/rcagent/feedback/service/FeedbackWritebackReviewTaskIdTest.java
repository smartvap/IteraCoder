package com.agenthub.ai.rcagent.feedback.service;

import com.agenthub.ai.rcagent.feedback.entity.FeedbackFlow;
import com.agenthub.ai.rcagent.feedback.model.KnowledgeSuggestion;
import com.alibaba.fastjson2.JSON;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 建议 → 审核任务映射：review_task_ids 跳过建审失败项，不能按建议下标直接取。
 */
class FeedbackWritebackReviewTaskIdTest {

    private static FeedbackFlow flow(List<Long> reviewTaskIds, KnowledgeSuggestion... suggestions) {
        FeedbackFlow flow = new FeedbackFlow();
        flow.setReviewTaskIds(JSON.toJSONString(reviewTaskIds));
        flow.setSuggestions(JSON.toJSONString(List.of(suggestions)));
        return flow;
    }

    private static KnowledgeSuggestion suggestion(Long reviewTaskId) {
        KnowledgeSuggestion s = new KnowledgeSuggestion();
        s.setTargetObjectType("METRIC");
        s.setReviewTaskId(reviewTaskId);
        return s;
    }

    @Test
    @DisplayName("首条建议建审失败时，后续建议仍拿到自己的审核任务 ID")
    void shouldUseSuggestionOwnTaskIdWhenListIsCompacted() {
        FeedbackFlow flow = flow(List.of(222L), suggestion(null), suggestion(222L));
        assertNull(FeedbackWritebackService.reviewTaskIdAt(flow, 0));
        assertEquals(222L, FeedbackWritebackService.reviewTaskIdAt(flow, 1));
    }

    @Test
    @DisplayName("旧快照无 reviewTaskId 时回退按下标取")
    void shouldFallbackToIndexForLegacySnapshot() {
        FeedbackFlow flow = flow(List.of(111L, 222L), suggestion(null), suggestion(null));
        assertEquals(111L, FeedbackWritebackService.reviewTaskIdAt(flow, 0));
        assertEquals(222L, FeedbackWritebackService.reviewTaskIdAt(flow, 1));
    }

    @Test
    @DisplayName("越界返回 null")
    void shouldReturnNullWhenOutOfRange() {
        FeedbackFlow flow = flow(List.of(), suggestion(null));
        assertNull(FeedbackWritebackService.reviewTaskIdAt(flow, 5));
    }
}
