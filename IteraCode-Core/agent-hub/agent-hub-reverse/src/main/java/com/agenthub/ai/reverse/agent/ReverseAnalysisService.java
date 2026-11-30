package com.agenthub.ai.reverse.agent;

import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseModule;
import com.agenthub.ai.reverse.mapper.ReverseClassMapper;
import com.agenthub.ai.reverse.mapper.ReverseJobMapper;
import com.agenthub.ai.reverse.mapper.ReverseModuleMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LLM 模块编排分析服务：作业开启 llmAnalyze 后由 Runner 在数据入库后调用。
 *
 * <p>流程：读 tb_reverse_class 按 module 分组 → 每批 ≤{@value #MODULES_PER_CALL} 个模块
 * （每模块取 methodCount Top-{@value #TOP_CLASSES_PER_MODULE} 代表类，控制上下文体积）
 * → 调主模型（qwen35-9b，复用 {@link ReverseAgentService} 的 primary 解析，不重复实现回退逻辑）
 * → 解析 JSON 结果写 tb_reverse_module → 回填 tb_reverse_class.module_name。</p>
 *
 * <p>容错：单批调用/解析失败跳过并记日志，不中断整体分析；模型幻觉出的模块名
 * （不在本批清单内）直接丢弃；无可用模型时抛异常由 Runner 捕获记日志。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-30
 */
@Slf4j
@Service
public class ReverseAnalysisService {

    /** 每模块送入 prompt 的代表类数（按 methodCount 取 Top-N） */
    private static final int TOP_CLASSES_PER_MODULE = 20;

    /** 每次 LLM 调用分析的模块数（分批，单批失败只丢一批） */
    private static final int MODULES_PER_CALL = 5;

    /** 思考型模型思考链计入 num_predict 配额，运行期兜底放大（同 ReverseAgentService 策略） */
    private static final int NUM_PREDICT = 2048;

    /**
     * 【新增 2026-11-30】分析优先使用的低温模型条目（spring.ai.models[].name）。
     * 为什么不用主模型：qwen35-9b 主条目 temperature=0.7，思考型模型会随机跑飞
     * （application-local.yml 已注释该已知问题：思考链耗尽 num_predict 后 content 为空），
     * 实测首跑分析返回空内容导致 0 入库；sqlchat-nl2sql 是同一 qwen35-9b 模型、
     * 温度压到 0.2，为确定性 JSON 任务的既定条目；未注册时回退主模型。
     */
    private static final String PREFERRED_MODEL = "sqlchat-nl2sql";

    /** 单批最多尝试次数（低温条目下仍偶发空输出/幻觉模块名时重试一次） */
    private static final int MAX_ATTEMPTS_PER_BATCH = 2;

    private static final String SYSTEM_PROMPT = """
            你是软件架构分析助手。根据每个模块的代表性类清单，为每个模块输出职责描述与关键类。
            只输出 JSON 数组，不要输出任何其他内容，格式：
            [{"moduleName":"与输入完全一致的模块名","description":"不超过60字的模块职责","keyClasses":["最多5个关键类fqn"]}]
            keyClasses 必须从该模块输入的代表类中挑选，fqn 使用斜杠分隔全限定名。""";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ReverseJobMapper jobMapper;
    private final ReverseClassMapper classMapper;
    private final ReverseModuleMapper moduleMapper;
    private final ReverseAgentService agentService;

    /** 主模型 ChatClient（模型 Bean 启动后不变，volatile 缓存避免每批重建） */
    private volatile ChatClient client;

    public ReverseAnalysisService(ReverseJobMapper jobMapper,
                                  ReverseClassMapper classMapper,
                                  ReverseModuleMapper moduleMapper,
                                  ReverseAgentService agentService) {
        this.jobMapper = jobMapper;
        this.classMapper = classMapper;
        this.moduleMapper = moduleMapper;
        this.agentService = agentService;
    }

    /**
     * 分析作业的模块编排：按类索引 module 分组 → 分批调主模型 → 写 tb_reverse_module
     * → 回填 tb_reverse_class.module_name（与 module 一致，标记该类已纳入分析）。
     *
     * @return 统计 {modules, analyzed, failedBatches}
     */
    public Map<String, Object> analyze(Long jobId) {
        ReverseJob job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new IllegalArgumentException("作业不存在: " + jobId);
        }
        List<ReverseClassInfo> classes = classMapper.selectList(
                new QueryWrapper<ReverseClassInfo>().eq("job_id", jobId));
        Map<String, List<ReverseClassInfo>> byModule = new LinkedHashMap<>();
        for (ReverseClassInfo c : classes) {
            if (c.getModule() == null || c.getModule().isBlank()) {
                continue;
            }
            byModule.computeIfAbsent(c.getModule(), k -> new ArrayList<>()).add(c);
        }
        if (byModule.isEmpty()) {
            log.info("[reverse-analysis] 无模块数据可分析: jobId={}", jobId);
            return stats(0, 0, 0);
        }
        // 重跑幂等：清掉上次分析结果
        moduleMapper.delete(new QueryWrapper<ReverseModule>().eq("job_id", jobId));

        ChatClient chatClient = client();
        List<String> modules = new ArrayList<>(byModule.keySet());
        int analyzed = 0;
        int failedBatches = 0;
        for (int i = 0; i < modules.size(); i += MODULES_PER_CALL) {
            List<String> batch = modules.subList(i, Math.min(i + MODULES_PER_CALL, modules.size()));
            try {
                int saved = 0;
                for (int attempt = 1; attempt <= MAX_ATTEMPTS_PER_BATCH && saved == 0; attempt++) {
                    String content = chatClient.prompt()
                            .system(SYSTEM_PROMPT)
                            .user(buildUserPrompt(job, batch, byModule))
                            .options(options())
                            .call().content();
                    saved = saveBatchResults(jobId, batch, content);
                    if (saved == 0) {
                        // 【新增 2026-11-30】失败可观测：记录原始输出前 400 字符（空内容/幻觉模块名均可定位）
                        log.warn("[reverse-analysis] 第 {} 批第 {} 次尝试未入库任何结果，模型输出前 400 字符：{}",
                                i / MODULES_PER_CALL + 1, attempt, truncate(content, 400));
                    }
                }
                analyzed += saved;
            } catch (Exception e) {
                failedBatches++;
                log.warn("[reverse-analysis] 第 {} 批模块分析失败: jobId={}, batch={}",
                        i / MODULES_PER_CALL + 1, jobId, batch, e);
            }
        }
        // 回填 module_name = module（分析覆盖全部模块；module 为空的类保持 null）
        classMapper.update(null, new UpdateWrapper<ReverseClassInfo>()
                .eq("job_id", jobId)
                .setSql("module_name = module"));
        log.info("[reverse-analysis] 完成: jobId={}, modules={}, analyzed={}, failedBatches={}",
                jobId, byModule.size(), analyzed, failedBatches);
        return stats(byModule.size(), analyzed, failedBatches);
    }

    // ==================== 内部辅助 ====================

    /** 组装用户 prompt：每模块列 Top-N 代表类（fqn[方法数]） */
    private String buildUserPrompt(ReverseJob job, List<String> batch,
                                   Map<String, List<ReverseClassInfo>> byModule) {
        StringBuilder sb = new StringBuilder();
        sb.append("作业：").append(job.getName()).append('\n');
        sb.append("模块与代表类（fqn[方法数]）：\n");
        for (String module : batch) {
            List<ReverseClassInfo> list = byModule.get(module);
            list.sort(Comparator.comparingInt(
                    (ReverseClassInfo c) -> c.getMethodCount() == null ? 0 : c.getMethodCount()).reversed());
            sb.append("【模块 ").append(module).append("】共 ").append(list.size()).append(" 类\n");
            for (ReverseClassInfo c : list.subList(0, Math.min(TOP_CLASSES_PER_MODULE, list.size()))) {
                sb.append("- ").append(c.getFqn())
                        .append(" [").append(c.getMethodCount() == null ? 0 : c.getMethodCount()).append("]\n");
            }
        }
        return sb.toString();
    }

    /** 解析模型输出并入库本批结果；返回成功入库条数（幻觉模块名丢弃） */
    private int saveBatchResults(Long jobId, List<String> batch, String content) throws Exception {
        if (content == null || content.isBlank()) {
            return 0;
        }
        String json = extractJsonArray(content);
        if (json == null) {
            log.warn("[reverse-analysis] 模型输出中未找到 JSON 数组，跳过该批: jobId={}", jobId);
            return 0;
        }
        Set<String> batchSet = new HashSet<>(batch);
        JsonNode arr = JSON.readTree(json);
        LocalDateTime now = LocalDateTime.now();
        int n = 0;
        for (JsonNode item : arr) {
            String moduleName = item.path("moduleName").asText(null);
            if (moduleName == null || !batchSet.contains(moduleName)) {
                continue;
            }
            JsonNode keys = item.path("keyClasses");
            moduleMapper.insert(ReverseModule.builder()
                    .jobId(jobId)
                    .moduleName(moduleName)
                    .description(item.path("description").asText(null))
                    .keyClasses(keys != null && keys.isArray() ? JSON.writeValueAsString(keys) : null)
                    .createdAt(now)
                    .build());
            n++;
        }
        return n;
    }

    /** 从模型输出提取 JSON 数组（容忍 ```json 围栏与思考链前后缀）；无则 null */
    private static String extractJsonArray(String content) {
        int start = content.indexOf('[');
        int end = content.lastIndexOf(']');
        return start < 0 || end <= start ? null : content.substring(start, end + 1);
    }

    /** 解析分析用模型：优先低温条目（见 PREFERRED_MODEL 注释），未注册回退主模型 */
    private ChatModel resolveModel() {
        ChatModel low = agentService.chatModelByName(PREFERRED_MODEL);
        return low != null ? low : agentService.primaryChatModel();
    }

    /** 主模型 ChatClient（懒加载 + 缓存；无模型抛异常由 Runner 捕获） */
    private ChatClient client() {
        ChatClient c = client;
        if (c == null) {
            synchronized (this) {
                if (client == null) {
                    ChatModel model = resolveModel();
                    if (model == null) {
                        throw new IllegalStateException("未配置可用的对话模型（请检查 spring.ai.models 与 spring.ai.primary）");
                    }
                    client = ChatClient.builder(model).build();
                }
                c = client;
            }
        }
        return c;
    }

    /** Ollama 模型运行期 options：只放大 num_predict（思考链占额度）；非 Ollama 不设 */
    private ChatOptions options() {
        ChatModel model = resolveModel();
        if (model == null || !(model.getDefaultOptions() instanceof OllamaChatOptions)) {
            return null;
        }
        return OllamaChatOptions.builder().numPredict(NUM_PREDICT).build();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Map<String, Object> stats(int modules, int analyzed, int failedBatches) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modules", modules);
        m.put("analyzed", analyzed);
        m.put("failedBatches", failedBatches);
        return m;
    }
}
