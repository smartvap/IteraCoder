package com.agenthub.ai.rcagent.engine.node;

import com.agenthub.ai.rcagent.engine.constant.RcaWorkflowKeys;
import com.agenthub.ai.workflow.event.WorkflowEventBus;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.alibaba.fastjson2.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * RCAgent SQL 规划节点：单次 LLM 将用户问题拆分为可执行的查询目标
 * （主表/时间范围/分组维度/筛选条件/聚合方式），供 SQL 生成 Agent 使用。
 */
@Slf4j
public class RcaSqlPlanNode implements NodeAction {

    private final WorkflowEventBus eventBus;
    private final ChatModel chatModel;

    public RcaSqlPlanNode(WorkflowEventBus eventBus, ChatModel chatModel) {
        this.eventBus = eventBus;
        this.chatModel = chatModel;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) throws Exception {
        String question = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.QUESTION, "");
        String retrievalContext = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.RETRIEVAL_CONTEXT, "");
        String dsId = RcaWorkflowKeys.extractStateText(state, RcaWorkflowKeys.DS_ID, "");
        String threadId = state.value(RcaWorkflowKeys.THREAD_ID_KEY)
                .map(Object::toString).orElse(null);
        publish(threadId, RcaWorkflowKeys.WORKFLOW_MESSAGE, "正在规划查询目标...", "RUNNING");

        String prompt = """
                你是查数 SQL 规划器。根据用户问题与检索到的口径/表结构上下文，输出 SQL 规划（不要写完整 SQL，只输出规划）。

                输出格式（Markdown）：
                - **查询目标**：一句话说明要查询什么
                - **候选主表**：表名与依据
                - **时间范围**：有则给出起止条件；无则写"未指定"
                - **分组维度**：如需按维度拆解，列出候选列；不需要写"无"
                - **筛选条件**：where 候选条件列表
                - **聚合方式**：SUM/COUNT/AVG 等及目标列
                - **风险提示**：涉及敏感表/字段、大表全扫、SELECT * 等，必须如实标注

                用户问题：%s
                数据源 ID：%s
                %s

                除上述 Markdown 规划外，必须在最后追加一段结构化要素（供归因建任务用，严格按格式，无法确定的写 -）：
                ===PLAN-META===
                metric: 被分析的核心指标名（如 订单量/投诉量）
                current_start: 本期开始 yyyy-MM-dd
                current_end: 本期结束 yyyy-MM-dd
                base_start: 对比期开始 yyyy-MM-dd
                base_end: 对比期结束 yyyy-MM-dd
                dimensions: 逗号分隔的候选维度列
                ===END===
                """.formatted(truncate(question, 1500), dsId,
                retrievalContext.isBlank() ? "" : "\n【检索上下文】\n" + truncate(retrievalContext, 4000));

        String plan = callModel(prompt);
        if (plan == null || plan.isBlank()) {
            log.warn("RCAgent SQL 规划 LLM 输出为空，使用降级规划, threadId={}", threadId);
            plan = "- **查询目标**：按问题直接查数（LLM 规划失败降级）\n- **风险提示**：规划失败，SQL 需经验证分级后执行";
        }
        Map<String, String> meta = parsePlanMeta(plan);
        // 结构化要素从规划正文中剥离：sql_generate 的输入保持纯规划文本
        plan = RcaNodeUtils.truncate(stripPlanMeta(plan), 4000);
        publish(threadId, RcaWorkflowKeys.SQL_PLAN, plan, "RUNNING");
        return planResult(plan, meta);
    }

    private static Map<String, Object> planResult(String plan, Map<String, String> meta) {
        Map<String, Object> result = new HashMap<>();
        result.put(RcaWorkflowKeys.SQL_PLAN, plan);
        putIfPresent(result, RcaWorkflowKeys.PLAN_METRIC, meta.get("metric"));
        putIfPresent(result, RcaWorkflowKeys.PLAN_CURRENT_START, meta.get("current_start"));
        putIfPresent(result, RcaWorkflowKeys.PLAN_CURRENT_END, meta.get("current_end"));
        putIfPresent(result, RcaWorkflowKeys.PLAN_BASE_START, meta.get("base_start"));
        putIfPresent(result, RcaWorkflowKeys.PLAN_BASE_END, meta.get("base_end"));
        putIfPresent(result, RcaWorkflowKeys.PLAN_DIMENSIONS,
                toJsonArray(meta.get("dimensions")));
        return result;
    }

    private static void putIfPresent(Map<String, Object> result, String key, String value) {
        if (value != null && !value.isBlank()) {
            result.put(key, value);
        }
    }

    /** 「渠道, 地区」→ ["渠道","地区"]；无维度返回 null（不写 state） */
    private static String toJsonArray(String csv) {
        if (csv == null || csv.isBlank()) {
            return null;
        }
        List<String> dims = new ArrayList<>();
        for (String part : csv.split("[,，、]")) {
            String dim = part.strip();
            if (!dim.isEmpty()) {
                dims.add(dim);
            }
        }
        return dims.isEmpty() ? null : JSON.toJSONString(dims);
    }

    /**
     * 解析 ===PLAN-META=== 块（解析不到返回空 Map，不阻断主链路）。
     * <p>只认块内的 key: value 行，块外内容忽略。</p>
     */
    static Map<String, String> parsePlanMeta(String text) {
        Map<String, String> meta = new HashMap<>();
        if (text == null || text.isBlank()) {
            return meta;
        }
        boolean inBlock = false;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.equalsIgnoreCase("===PLAN-META===")) {
                inBlock = true;
                continue;
            }
            if (line.equalsIgnoreCase("===END===")) {
                break;
            }
            if (!inBlock || line.isEmpty()) {
                continue;
            }
            int idx = line.indexOf(':');
            if (idx <= 0) {
                continue;
            }
            String key = line.substring(0, idx).strip();
            String value = line.substring(idx + 1).strip();
            if (!value.isEmpty() && !"-".equals(value)) {
                meta.put(key, value);
            }
        }
        return meta;
    }

    /** 去掉结构化要素块，保留纯规划文本 */
    static String stripPlanMeta(String text) {
        if (text == null) {
            return "";
        }
        int start = text.indexOf("===PLAN-META===");
        if (start < 0) {
            return text;
        }
        int end = text.indexOf("===END===", start);
        String tail = end < 0 ? "" : text.substring(end + "===END===".length());
        return (text.substring(0, start) + tail).strip();
    }

    private String callModel(String prompt) {
        try {
            StringBuilder sb = new StringBuilder();
            if (chatModel instanceof StreamingChatModel) {
                StreamingChatModel streaming = (StreamingChatModel) chatModel;
                streaming.stream(new Prompt(new UserMessage(prompt)))
                        .doOnNext(chunk -> {
                            String text = chunk.getResult() != null && chunk.getResult().getOutput() != null
                                    ? chunk.getResult().getOutput().getText() : "";
                            if (text != null) sb.append(text);
                        })
                        .blockLast();
            } else {
                String result = chatModel.call(new Prompt(new UserMessage(prompt)))
                        .getResult().getOutput().getText();
                if (result != null) sb.append(result);
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("RCAgent SQL 规划 LLM 调用失败: {}", RcaNodeUtils.truncate(String.valueOf(e.getMessage()), 200));
            return null;
        }
    }

    private void publish(String threadId, String key, String value, String status) {
        if (eventBus == null || threadId == null) return;
        eventBus.publish(threadId, key, value, status);
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, max) + "...[已截断]";
    }
}
