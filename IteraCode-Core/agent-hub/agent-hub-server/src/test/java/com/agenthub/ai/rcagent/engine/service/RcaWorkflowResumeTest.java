package com.agenthub.ai.rcagent.engine.service;

import com.agenthub.ai.rcagent.engine.config.RcaWorkflowGraphConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * recover 续跑点语义：MEDIUM/HIGH 未经人工放行不得直达执行节点。
 */
class RcaWorkflowResumeTest {

    @Test
    @DisplayName("MED/HIGH 未见决策 → 回审核节点，不得直接执行")
    void shouldReturnToReviewWhenMediumOrHighNotApproved() {
        assertEquals(RcaWorkflowGraphConfig.RCA_REVIEW_NODE,
                RcaWorkflowService.resumeAfterRisk("MEDIUM", ""));
        assertEquals(RcaWorkflowGraphConfig.RCA_REVIEW_NODE,
                RcaWorkflowService.resumeAfterRisk("HIGH", ""));
        assertEquals(RcaWorkflowGraphConfig.RCA_REVIEW_NODE,
                RcaWorkflowService.resumeAfterRisk("HIGH", "REJECTED"));
        assertEquals(RcaWorkflowGraphConfig.RCA_REVIEW_NODE,
                RcaWorkflowService.resumeAfterRisk("MEDIUM", "TERMINATED"));
    }

    @Test
    @DisplayName("SENT_BACK 打回重写 → 回 SQL 生成节点")
    void shouldGoBackToGenerateWhenSentBack() {
        assertEquals(RcaWorkflowGraphConfig.RCA_SQL_GENERATE_NODE,
                RcaWorkflowService.resumeAfterRisk("MEDIUM", "SENT_BACK"));
        assertEquals(RcaWorkflowGraphConfig.RCA_SQL_GENERATE_NODE,
                RcaWorkflowService.resumeAfterRisk("HIGH", "SENT_BACK"));
    }

    @Test
    @DisplayName("LOW 或已 APPROVED → 执行节点")
    void shouldExecuteWhenLowOrApproved() {
        assertEquals(RcaWorkflowGraphConfig.RCA_EXECUTE_NODE,
                RcaWorkflowService.resumeAfterRisk("LOW", ""));
        assertEquals(RcaWorkflowGraphConfig.RCA_EXECUTE_NODE,
                RcaWorkflowService.resumeAfterRisk("MEDIUM", "APPROVED"));
        assertEquals(RcaWorkflowGraphConfig.RCA_EXECUTE_NODE,
                RcaWorkflowService.resumeAfterRisk("HIGH", "APPROVED"));
    }
}
