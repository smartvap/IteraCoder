package com.agenthub.ai.reverse.agent;

import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseModule;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import com.agenthub.ai.reverse.mapper.ReverseClassEdgeMapper;
import com.agenthub.ai.reverse.mapper.ReverseClassMapper;
import com.agenthub.ai.reverse.mapper.ReverseJobMapper;
import com.agenthub.ai.reverse.mapper.ReverseModuleMapper;
import com.agenthub.ai.reverse.mapper.ReverseToolCallMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 逆向问答 Agent 的工具集：8 个 {@code @Tool} 方法，供模型（qwen35-9b）在回答前查询
 * 逆向作业的结构数据（类索引 / 依赖边 / 作业统计 / LLM 模块编排分析）。
 *
 * <p>全部复用既有 mapper（B-01/B-02 迁移成果），不做任何写库；每次工具调用结束都会
 * 写一条审计记录到 tb_reverse_tool_call（toolName/argsJson/resultRows/elapsedMs/jobId），
 * 并登记进本轮调用收集器（ThreadLocal），供 {@link ReverseAgentService} 判断
 * insufficientEvidence（本轮无任何工具调用 → 回答缺证据）。</p>
 *
 * <p>线程模型：Spring AI 默认 ToolCallingManager 在调用线程内同步执行工具方法，
 * 因此 ThreadLocal 收集器是可靠的；{@code beginRound()/endRound()} 由 ask() 在同一线程成对调用。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class ReverseAgentTools {

    /** 类名模糊检索与 topN 类查询的默认/上限条数：防止单次工具结果撑爆上下文 */
    private static final int DEFAULT_TOP_N = 10;
    private static final int DEFAULT_SEARCH_LIMIT = 20;
    private static final int MAX_TOP_N = 50;

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    /** 本轮工具调用收集器（key=线程；由 ReverseAgentService.beginRound/endRound 管理） */
    private static final ThreadLocal<List<ReverseToolCall>> ROUND_CALLS = new ThreadLocal<>();

    /**
     * 【新增 2026-12-08】本轮工具调用实时回调（key=线程；流式端点 /chat/stream 推送
     * 工具进度事件用）。与 ROUND_CALLS 同线程模型：Spring AI 默认 ToolCallingManager
     * 在调用线程内同步执行工具方法，ThreadLocal 回调可靠。
     * 原代码：无此回调（工具调用只在轮次结束后随 ReverseChatResult 一次性返回，
     *       流式端点无法实时推送「正在调用某工具」进度）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    private static final ThreadLocal<java.util.function.Consumer<ReverseToolCall>> ROUND_LISTENER = new ThreadLocal<>();

    private final ReverseJobMapper reverseJobMapper;
    private final ReverseClassMapper reverseClassMapper;
    private final ReverseClassEdgeMapper reverseClassEdgeMapper;
    private final ReverseToolCallMapper reverseToolCallMapper;
    private final ReverseModuleMapper reverseModuleMapper;

    /**
     * 查询逆向作业统计信息（部署包/单元/类/方法/依赖边数量与作业状态）。
     *
     * @param jobId 逆向作业 ID
     * @return 统计 JSON；作业不存在时返回明确的无数据文案
     */
    @Tool(name = "reverse_job_stats",
            description = "查询逆向作业的统计信息：部署包数、单元数、类数、方法数、依赖边数与作业状态。"
                    + "统计类问题（如「这个作业有多少个类」）必须先调用本工具。")
    public String reverseJobStats(
            @ToolParam(description = "逆向作业 ID") Long jobId) {
        long start = System.currentTimeMillis();
        ReverseJob job = jobId == null ? null : reverseJobMapper.selectById(jobId);
        String result;
        int rows;
        if (job == null) {
            rows = 0;
            result = "未查询到作业 jobId=" + jobId + " 的统计信息（作业可能不存在）";
        } else {
            rows = 1;
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("jobNo", job.getJobNo());
            stats.put("name", job.getName());
            stats.put("status", job.getStatus());
            stats.put("packageCount", job.getPackageCount());
            stats.put("unitCount", job.getUnitCount());
            stats.put("classCount", job.getClassCount());
            stats.put("methodCount", job.getMethodCount());
            stats.put("edgeCount", job.getEdgeCount());
            result = toJson(stats);
        }
        record(jobId, "reverse_job_stats", args("jobId", jobId), rows, start);
        return result;
    }

    /**
     * 列出作业解析出的部署包/模块名称清单（类索引表 module 去重）。
     *
     * @param jobId 逆向作业 ID
     * @return 模块名 JSON 数组；无数据时返回明确文案
     */
    @Tool(name = "reverse_module_list",
            description = "列出逆向作业解析出的部署包/模块名称清单（来自类索引表的去重 module）。"
                    + "用户问「有哪些部署包/模块」时调用。")
    public String reverseModuleList(
            @ToolParam(description = "逆向作业 ID") Long jobId) {
        long start = System.currentTimeMillis();
        List<Map<String, Object>> raw = jobId == null ? List.of() : reverseClassMapper.selectMaps(
                new QueryWrapper<ReverseClassInfo>().select("DISTINCT module").eq("job_id", jobId));
        List<String> modules = new ArrayList<>();
        for (Map<String, Object> row : raw) {
            Object module = row.get("module");
            if (module instanceof String s && !s.isBlank()) {
                modules.add(s);
            }
        }
        modules.sort(String::compareTo);
        String result = modules.isEmpty()
                ? "未查询到部署包/模块（该作业可能尚未完成类解析）"
                : toJson(args("count", modules.size(), "modules", modules));
        record(jobId, "reverse_module_list", args("jobId", jobId), modules.size(), start);
        return result;
    }

    /**
     * 查询被依赖最多的类 Top-N（按入边权重汇总，module 为空统计全作业）。
     *
     * @param jobId  逆向作业 ID
     * @param module 部署包/模块名，可为空
     * @param topN   返回条数上限，默认 10、最大 50
     * @return fqn/name/pkg/weight 的 JSON 数组
     */
    @Tool(name = "reverse_top_referenced",
            description = "查询被依赖最多的类 Top-N（按入边权重汇总，即「核心类/被最多类引用的类」）。"
                    + "module 传空表示统计整个作业。")
    public String reverseTopReferenced(
            @ToolParam(description = "逆向作业 ID") Long jobId,
            @ToolParam(description = "部署包/模块名，可为空表示全作业", required = false) String module,
            @ToolParam(description = "返回条数上限，默认 10、最大 50", required = false) Integer topN) {
        long start = System.currentTimeMillis();
        int n = clampTopN(topN);
        List<Map<String, Object>> list = jobId == null
                ? List.of()
                : reverseClassEdgeMapper.topReferenced(jobId, module, n);
        String result = list.isEmpty()
                ? "未查询到被依赖最多的类（module=" + module + "，作业可能没有依赖边数据）"
                : toJson(args("topN", n, "items", list));
        record(jobId, "reverse_top_referenced", args("jobId", jobId, "module", module, "topN", n),
                list.size(), start);
        return result;
    }

    /**
     * 查询某类依赖了谁（出边 Top-N）。
     *
     * @param jobId 逆向作业 ID
     * @param fqn   类全限定名（斜杠分隔），可先用 reverse_class_search 确认
     * @param topN  返回条数上限，默认 10、最大 50
     * @return 被依赖类 fqn 与权重合计的 JSON 数组
     */
    @Tool(name = "reverse_class_dependencies",
            description = "查询某个类依赖了哪些类（出边 Top-N，按权重降序）。fqn 必须是斜杠分隔的"
                    + "全限定名，不确定时先用 reverse_class_search 检索确认。")
    public String reverseClassDependencies(
            @ToolParam(description = "逆向作业 ID") Long jobId,
            @ToolParam(description = "类全限定名，斜杠分隔，如 com/huawei/crm3ms/order/service/OrderService") String fqn,
            @ToolParam(description = "返回条数上限，默认 10、最大 50", required = false) Integer topN) {
        long start = System.currentTimeMillis();
        int n = clampTopN(topN);
        List<Map<String, Object>> list = isBlank(jobId, fqn)
                ? List.of()
                : reverseClassEdgeMapper.topOut(jobId, fqn, n);
        String result = list.isEmpty()
                ? "未查询到 " + fqn + " 的依赖类（fqn 可能不正确，请先用 reverse_class_search 确认）"
                : toJson(args("queryFqn", fqn, "topN", n, "items", list));
        record(jobId, "reverse_class_dependencies", args("jobId", jobId, "fqn", fqn, "topN", n),
                list.size(), start);
        return result;
    }

    /**
     * 查询谁依赖了某类（入边 Top-N）。
     *
     * @param jobId 逆向作业 ID
     * @param fqn   类全限定名（斜杠分隔），可先用 reverse_class_search 确认
     * @param topN  返回条数上限，默认 10、最大 50
     * @return 依赖方类 fqn 与权重合计的 JSON 数组
     */
    @Tool(name = "reverse_class_callers",
            description = "查询哪些类依赖了某个类（入边 Top-N，按权重降序，即「该类的调用方/上游」）。"
                    + "fqn 必须是斜杠分隔的全限定名，不确定时先用 reverse_class_search 检索确认。")
    public String reverseClassCallers(
            @ToolParam(description = "逆向作业 ID") Long jobId,
            @ToolParam(description = "类全限定名，斜杠分隔，如 com/huawei/crm3ms/order/service/OrderService") String fqn,
            @ToolParam(description = "返回条数上限，默认 10、最大 50", required = false) Integer topN) {
        long start = System.currentTimeMillis();
        int n = clampTopN(topN);
        List<Map<String, Object>> list = isBlank(jobId, fqn)
                ? List.of()
                : reverseClassEdgeMapper.topIn(jobId, fqn, n);
        String result = list.isEmpty()
                ? "未查询到依赖 " + fqn + " 的类（fqn 可能不正确，请先用 reverse_class_search 确认）"
                : toJson(args("queryFqn", fqn, "topN", n, "items", list));
        record(jobId, "reverse_class_callers", args("jobId", jobId, "fqn", fqn, "topN", n),
                list.size(), start);
        return result;
    }

    /**
     * 查询单个类的详情（文件路径/行号/方法数等）。
     *
     * @param jobId 逆向作业 ID
     * @param fqn   类全限定名（斜杠分隔）
     * @return 类索引 JSON；查无此类时提示先用检索工具确认 fqn
     */
    @Tool(name = "reverse_class_detail",
            description = "查询单个类的详情：全限定名、包、所属模块、类型、父类、源码文件路径、"
                    + "起止行号、方法数、是否业务类。fqn 必须是斜杠分隔的全限定名。")
    public String reverseClassDetail(
            @ToolParam(description = "逆向作业 ID") Long jobId,
            @ToolParam(description = "类全限定名，斜杠分隔，如 com/huawei/crm3ms/order/service/OrderService") String fqn) {
        long start = System.currentTimeMillis();
        ReverseClassInfo cls = isBlank(jobId, fqn)
                ? null
                : reverseClassMapper.selectOne(new QueryWrapper<ReverseClassInfo>()
                        .eq("job_id", jobId).eq("fqn", fqn));
        String result;
        int rows;
        if (cls == null) {
            rows = 0;
            result = "未查询到该类 jobId=" + jobId + " fqn=" + fqn
                    + "（请先用 reverse_class_search 确认准确的 fqn）";
        } else {
            rows = 1;
            result = toJson(cls);
        }
        record(jobId, "reverse_class_detail", args("jobId", jobId, "fqn", fqn), rows, start);
        return result;
    }

    /**
     * 按关键字模糊检索类（匹配简单类名或全限定名）。
     *
     * @param jobId 逆向作业 ID
     * @param kw    类名/全限定名关键字
     * @param limit 返回条数上限，默认 20、最大 50
     * @return 类索引 JSON 数组（含准确 fqn，供后续依赖/详情查询使用）
     */
    @Tool(name = "reverse_class_search",
            description = "按关键字模糊检索类（匹配简单类名或全限定名），返回类索引列表。"
                    + "这是定位准确 fqn 的首选工具：拿到 fqn 后再查详情或依赖关系。")
    public String reverseClassSearch(
            @ToolParam(description = "逆向作业 ID") Long jobId,
            @ToolParam(description = "类名或全限定名关键字，如 OrderService、order") String kw,
            @ToolParam(description = "返回条数上限，默认 20、最大 50", required = false) Integer limit) {
        long start = System.currentTimeMillis();
        int n = clampLimit(limit);
        List<ReverseClassInfo> list = isBlank(jobId, kw)
                ? List.of()
                : reverseClassMapper.search(jobId, kw, n);
        String result = list.isEmpty()
                ? "未检索到匹配关键字「" + kw + "」的类"
                : toJson(args("count", list.size(), "items", list));
        record(jobId, "reverse_class_search", args("jobId", jobId, "kw", kw, "limit", n),
                list.size(), start);
        return result;
    }

    /**
     * 【新增 2026-11-30】查询 LLM 模块编排分析结果（tb_reverse_module：模块职责 + 关键类）。
     * 功能：回答「系统分几个模块/各模块职责」类问题；与既有 reverse_module_list（仅模块名清单）
     * 区分：本工具返回 LLM 生成的职责描述与关键类。
     * 原代码：无此工具（LLM 编排分析能力引入前，模块职责类问题只能靠类索引 module 清单推测）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    @Tool(name = "reverse_module_analysis",
            description = "查询逆向作业的 LLM 模块编排分析结果：每个模块的职责描述与关键类。"
                    + "用户问「系统分几个模块」「各模块职责是什么」「架构怎么划分」时必须调用本工具；"
                    + "仅查模块名清单用 reverse_module_list。")
    public String reverseModuleAnalysis(
            @ToolParam(description = "逆向作业 ID") Long jobId) {
        long start = System.currentTimeMillis();
        List<ReverseModule> list = jobId == null ? List.of()
                : reverseModuleMapper.selectList(new QueryWrapper<ReverseModule>()
                        .eq("job_id", jobId).orderByAsc("id"));
        String result = list.isEmpty()
                ? "该作业尚无模块编排分析结果（可能创建作业时未开启 llmAnalyze，或分析未执行）"
                : toJson(args("count", list.size(), "items", list));
        record(jobId, "reverse_module_analysis", args("jobId", jobId), list.size(), start);
        return result;
    }

    // ==================== 本轮调用收集（供 ReverseAgentService 判断 insufficientEvidence） ====================

    /**
     * 开始新一轮问答：初始化并绑定本轮工具调用收集器。
     *
     * @return 本轮收集器列表（工具方法会向其中追加记录，ask 结束后读取）
     */
    List<ReverseToolCall> beginRound() {
        List<ReverseToolCall> list = new ArrayList<>();
        ROUND_CALLS.set(list);
        return list;
    }

    /**
     * 【新增 2026-12-08】开始新一轮问答并绑定工具调用实时回调（流式端点用）。
     * 功能：每次工具调用完成时（审计记录构建后）实时回调 listener，供 SSE 端点推送
     * 工具进度事件；回调异常被吞掉（不影响工具执行与收集）。
     * 原代码：无此重载（beginRound 只绑定收集器，无实时通知能力）。
     * @param listener 工具调用实时回调，可 null（等价 beginRound()）
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    List<ReverseToolCall> beginRound(java.util.function.Consumer<ReverseToolCall> listener) {
        ROUND_LISTENER.set(listener);
        return beginRound();
    }

    /**
     * 结束本轮问答：解绑收集器（不清理列表内容，ask 仍可读取已收集的记录）。
     * 【修改 2026-12-08】同时解绑实时回调，避免线程复用时回调泄漏到下一轮。
     * 原代码：void endRound() { ROUND_CALLS.remove(); }
     * 问题：新增 ROUND_LISTENER 后若只清收集器，回调会残留到同线程下一轮问答。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    void endRound() {
        ROUND_CALLS.remove();
        ROUND_LISTENER.remove();
    }

    // ==================== 内部辅助 ====================

    /**
     * 记录一次工具调用：写审计表 tb_reverse_tool_call（尽力而为，失败不影响工具结果），
     * 并登记进本轮收集器（无论审计是否成功都登记，保证 insufficientEvidence 判定准确）。
     */
    private void record(Long jobId, String toolName, Object args, int resultRows, long startMs) {
        ReverseToolCall call = ReverseToolCall.builder()
                .jobId(jobId)
                .toolName(toolName)
                .argsJson(toJson(args))
                .resultRows(resultRows)
                .elapsedMs((int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs))
                .createdAt(LocalDateTime.now())
                .build();
        try {
            reverseToolCallMapper.insert(call);
        } catch (Exception e) {
            log.warn("写入 tb_reverse_tool_call 失败: toolName={}, jobId={}", toolName, jobId, e);
        }
        List<ReverseToolCall> round = ROUND_CALLS.get();
        if (round != null) {
            round.add(call);
        }
        // 【新增 2026-12-08】通知本轮实时回调（流式端点推送工具进度事件）；异常吞掉不影响工具结果
        java.util.function.Consumer<ReverseToolCall> listener = ROUND_LISTENER.get();
        if (listener != null) {
            try {
                listener.accept(call);
            } catch (Exception e) {
                log.warn("工具调用实时回调执行失败: toolName={}", toolName, e);
            }
        }
    }

    /** 构造工具入参 JSON（保持 put 顺序，容忍 null 值） */
    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    /** 序列化为 JSON 字符串；失败时退化为 toString */
    private static String toJson(Object o) {
        try {
            return JSON_MAPPER.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    /** jobId 或关键字为空即视为无效查询 */
    private static boolean isBlank(Long jobId, String kw) {
        return jobId == null || kw == null || kw.isBlank();
    }

    /** topN 归一化：null/非正取默认 10，超过 50 截断到 50 */
    private static int clampTopN(Integer topN) {
        if (topN == null || topN <= 0) {
            return DEFAULT_TOP_N;
        }
        return Math.min(topN, MAX_TOP_N);
    }

    /** 检索条数归一化：null/非正取默认 20，超过 50 截断到 50 */
    private static int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_SEARCH_LIMIT;
        }
        return Math.min(limit, MAX_TOP_N);
    }
}
