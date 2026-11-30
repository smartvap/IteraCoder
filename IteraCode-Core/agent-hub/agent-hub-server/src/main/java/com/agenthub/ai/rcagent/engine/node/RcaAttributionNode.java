package com.agenthub.ai.rcagent.engine.node;

import com.agenthub.ai.rcagent.attribution.dto.AttributionAnalyzeRequest;
import com.agenthub.ai.rcagent.attribution.service.AttributionService;
import com.agenthub.ai.rcagent.attribution.vo.AttributionResultVO;
import com.agenthub.ai.rcagent.attribution.vo.ConclusionVO;
import com.agenthub.ai.rcagent.engine.constant.RcaWorkflowKeys;
import com.agenthub.ai.workflow.event.WorkflowEventBus;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * RCAgent 归因节点：调用 module-007 归因服务（{@link AttributionService#analyze}）产出结论。
 *
 * <p>入参要素来自 {@code RcaSqlPlanNode} 的结构化规划（metric/本期/对比期/dimensions）。
 * 要素不全（规划未给出指标或时间范围）或归因服务调用失败时，降级为原有的「归因衔接说明」文案，
 * 不阻断主链路，也不臆造结论。</p>
 */
@Slf4j
public class RcaAttributionNode implements NodeAction {

    private final WorkflowEventBus eventBus;
    /** 归因服务（module-007；未接入时该节点只产出衔接说明） */
    private final AttributionService attributionService;

    public RcaAttributionNode(WorkflowEventBus eventBus, AttributionService attributionService) {
        this.eventBus = eventBus;
        this.attributionService = attributionService;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) throws Exception {
        String question = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.QUESTION, "");
        String queryResult = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.QUERY_RESULT, "");
        String dsId = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.DS_ID, "");
        String metric = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_METRIC, "");
        String currentStart = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_CURRENT_START, "");
        String currentEnd = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_CURRENT_END, "");
        String baseStart = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_BASE_START, "");
        String baseEnd = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_BASE_END, "");
        String dimensions = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.PLAN_DIMENSIONS, "");
        String threadId = state.value(RcaWorkflowKeys.THREAD_ID_KEY)
                .map(Object::toString).orElse(null);

        publish(threadId, RcaWorkflowKeys.WORKFLOW_MESSAGE, "正在归因分析...", "RUNNING");

        String attributionResult = analyze(threadId, dsId, metric, currentStart, currentEnd,
                baseStart, baseEnd, dimensions, question, queryResult);
        if (attributionResult == null || attributionResult.isBlank()) {
            attributionResult = fallbackText(queryResult);
        }
        attributionResult = RcaNodeUtils.truncate(attributionResult, 5000);
        log.info("RCAgent 归因节点完成, threadId={}, question='{}'", threadId,
                RcaNodeUtils.truncate(question, 80));
        publish(threadId, RcaWorkflowKeys.ATTRIBUTION_RESULT, attributionResult, "RUNNING");
        return Map.of(RcaWorkflowKeys.ATTRIBUTION_RESULT, attributionResult);
    }

    /** 调归因服务；任何不满足条件或异常都返回 null（由调用方降级） */
    private String analyze(String threadId, String dsId, String metric, String currentStart,
            String currentEnd, String baseStart, String baseEnd, String dimensions,
            String question, String queryResult) {
        if (attributionService == null) {
            log.info("RCAgent 归因服务未接入，输出归因衔接说明, threadId={}", threadId);
            return null;
        }
        if (metric.isBlank() || currentStart.isBlank() || currentEnd.isBlank()) {
            log.info("RCAgent 规划缺少指标/时间范围（metric='{}'），跳过归因计算, threadId={}", metric, threadId);
            return null;
        }
        try {
            AttributionAnalyzeRequest request = new AttributionAnalyzeRequest();
            request.setDsId(dsId);
            request.setMetricName(metric);
            request.setCurrentStart(currentStart);
            request.setCurrentEnd(currentEnd);
            request.setBaseStart(baseStart.isBlank() ? null : baseStart);
            request.setBaseEnd(baseEnd.isBlank() ? null : baseEnd);
            request.setDimensions(parseDimensions(dimensions));
            request.setQuestion(question);
            request.setThreadId(threadId);
            if (!queryResult.isBlank()) {
                request.setQueryContext(Map.of("query_result", RcaNodeUtils.truncate(queryResult, 2000)));
            }
            return formatResult(attributionService.analyze(request));
        } catch (Exception e) {
            log.warn("RCAgent 归因分析失败，降级为衔接说明: threadId={}, {}",
                    threadId, RcaNodeUtils.truncate(String.valueOf(e.getMessage()), 200));
            return null;
        }
    }

    private static List<String> parseDimensions(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JSONArray array = JSON.parseArray(json);
            List<String> dims = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                String dim = array.getString(i);
                if (dim != null && !dim.isBlank()) {
                    dims.add(dim.strip());
                }
            }
            return dims.isEmpty() ? null : dims;
        } catch (Exception e) {
            return null;
        }
    }

    /** 归因结果 → 文本（供 result_summary / 审核通道展示） */
    static String formatResult(AttributionResultVO vo) {
        if (vo == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder("【归因结论】\n");
        String summary = vo.getSummary();
        if (summary == null || summary.isBlank()) {
            summary = mainFactorSummary(vo.getConclusion());
        }
        sb.append(summary == null || summary.isBlank() ? "（归因服务未返回结论摘要）" : summary);
        if (vo.getTask() != null && vo.getTask().getTaskId() != null) {
            sb.append("\n任务ID：").append(vo.getTask().getTaskId());
        }
        if (vo.getPendingReview() != null) {
            sb.append("\n该结论需人工审核，请在归因审核界面处理");
        }
        if (vo.getDegraded() != null && vo.getDegraded().getReason() != null
                && !vo.getDegraded().getReason().isBlank()) {
            sb.append("\n说明：").append(vo.getDegraded().getReason());
        }
        return sb.toString();
    }

    private static String mainFactorSummary(ConclusionVO conclusion) {
        if (conclusion == null || conclusion.getMainFactor() == null) {
            return null;
        }
        ConclusionVO.FactorBrief main = conclusion.getMainFactor();
        return "主因子：" + main.getDimensionLabel() + "=" + main.getSegmentValue()
                + "（贡献比例 " + main.getContributionRatio() + "）";
    }

    /** 兜底文案：要素不全/服务不可用时说明未做归因计算，避免当作结论误导 */
    private String fallbackText(String queryResult) {
        return """
                【归因衔接说明】
                本次未执行归因计算（规划未给出可用的指标/时间范围，或归因服务不可用）。
                已进入归因分析衔接，如需要请补充指标口径与对比时间后重试。

                当前查询结果摘要：
                %s
                """.formatted(RcaNodeUtils.truncate(queryResult.isBlank() ? "（无查询结果）" : queryResult, 3000));
    }

    private void publish(String threadId, String key, String value, String status) {
        if (eventBus == null || threadId == null) return;
        eventBus.publish(threadId, key, value, status);
    }
}
