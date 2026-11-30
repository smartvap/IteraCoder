package com.agenthub.ai.reverse.agent;

import com.agenthub.ai.reverse.config.ReverseModelProperties;
import com.agenthub.ai.reverse.dto.ReverseChatResult;
import com.agenthub.ai.reverse.dto.ReverseModelInfo;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 逆向问答 Agent 服务：接 Spring AI 对话模型（qwen35-9b），带 7 个结构查询工具回答
 * 逆向作业相关问题。
 *
 * <p>复用 sqlchat/rcagent 既有接入模式：模型由 server 的 LLMConfig 按
 * {@code spring.ai.models[]} 动态注册为 {@code {name}ChatModel} Bean，本服务注入
 * {@code Map<String, ChatModel>} 并按 {@code spring.ai.primary}（local 为 qwen35-9b）
 * 解析主模型；Ollama 判断沿用 sqlchat 的 {@code getDefaultOptions() instanceof OllamaChatOptions}
 * 写法（不能用类名判断，外层有 LoggingChatModel 包装）。</p>
 *
 * <p>【新增 2026-11-24】模型选择：ask 支持指定模型名（spring.ai.models[].name），
 * 按 {@code {name}ChatModel} 从注入 Map 取模型；取不到或本地 Ollama 无此模型时回退
 * 主模型并在回答文案中说明；ChatClient 按模型名缓存（模型 Bean 启动后不变，构建有
 * 固定开销，避免每次提问重建）。listModels 供前端模型下拉：从 Bean 名提取模型名，
 * Ollama 类型与本地 /api/tags 实际列表比对可用性与文件大小（复用 server LLMConfig
 * 注册的共享 OllamaApi Bean，base-url 与模型接入同源配置，不硬编码）。</p>
 *
 * <p>模型参数策略：温度沿用 local 配置（yml 已设定的字段优先级高于运行期 options，
 * 代码覆盖实测无效，见 application-local.yml 注释），代码只把 Ollama 的
 * {@code num_predict} 兜底放大到 2048——qwen35-9b 是思考型模型，思考链会计入
 * num_predict 配额，不放大会出现「只思考不回答」。不关闭思考链（关闭需传
 * disableThinking，sqlchat 的 NL→SQL 场景才这么做，问答场景保留推理）。</p>
 *
 * <p>防编造机制：system prompt 硬性要求「先调工具再回答、数值必须来自工具结果、
 * 查无数据必须明说」；工具调用全部落审计表 tb_reverse_tool_call，若本轮一次工具
 * 都没调用（模型拒答工具或直接输出），{@code insufficientEvidence=true} 供前端提示。
 * 该机制与模型选择无关，任意模型回答均走同一 system prompt 与工具审计。</p>
 *
 * <p>异常处理：任何环节失败（模型不可达、超时、配置缺失等）都不向上抛异常，
 * 返回友好错误文案 + insufficientEvidence=true，避免 500。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Slf4j
@Service
public class ReverseAgentService {

    /** 思考型模型（qwen35-9b）思考链计入 num_predict 配额，运行期兜底放大，给足作答空间 */
    private static final int NUM_PREDICT = 2048;

    private static final String SYSTEM_PROMPT = """
            你是逆向工程结构问答助手，基于指定逆向作业（jobId）解析出的类索引与依赖边数据回答问题。
            硬性要求：
            1. 必须先调用工具查询真实数据后再回答，禁止在未调用任何工具的情况下给出结构结论；
            2. 所有类名、包名、模块名与数值必须来自工具返回结果，禁止编造或猜测；
            3. 用中文回答，并附上引用的工具名与关键数值（如类数、边数、权重）；
             4. 工具返回空结果时，必须明确说明「未查询到数据」，禁止据此推测或编造内容；
             5. 类全限定名（fqn）是斜杠分隔格式（如 com/huawei/crm3ms/order/service/OrderService），
                不确定时先用 reverse_class_search 检索确认准确 fqn，再查详情或依赖。
             6. 模块划分与职责类问题（如「系统分几个模块」「各模块职责」）必须调用
                reverse_module_analysis 查询 LLM 编排分析结果；该结果缺失时如实说明
                （仅查模块名清单用 reverse_module_list）。""";

    private final ReverseAgentTools reverseAgentTools;

    /** 全部已注册对话模型（key=Bean 名 {name}ChatModel，由 server LLMConfig 动态注册） */
    private final Map<String, ChatModel> chatModels;

    /** 解析后的主模型名（primary 缺失时回退第一个注册模型名；无模型时为 null） */
    private final String primaryName;

    /** 解析后的主模型（primary 缺失时回退第一个注册模型；无可模型时为 null） */
    private final ChatModel chatModel;

    /**
     * 【新增 2026-11-24】ChatClient 按模型名缓存。
     * 为什么缓存：ChatClient.builder().build() 有固定构建开销，且模型 Bean 启动注册后
     * 不再变化，按模型名缓存可避免每次提问重建；并发提问用 ConcurrentHashMap 保证安全。
     */
    private final ConcurrentHashMap<String, ChatClient> clientCache = new ConcurrentHashMap<>();

    /**
     * 【新增 2026-11-24】共享 OllamaApi（server LLMConfig 的 sharedOllamaApi Bean）。
     * 为什么注入它：base-url 由 LLMConfig 从 spring.ai.ollama.base-url 同源配置构建，
     * 复用即与模型接入同源，避免本模块再读一遍配置造成两处漂移。
     */
    private final OllamaApi ollamaApi;

    /** 【新增 2026-11-24】spring.ai 模型清单绑定（listModels 以配置为唯一事实来源） */
    private final ReverseModelProperties modelProperties;

    public ReverseAgentService(Map<String, ChatModel> chatModels,
                               ReverseAgentTools reverseAgentTools,
                               OllamaApi ollamaApi,
                               ReverseModelProperties modelProperties) {
        this.chatModels = chatModels;
        this.reverseAgentTools = reverseAgentTools;
        this.ollamaApi = ollamaApi;
        this.modelProperties = modelProperties;
        // 复用 sqlchat 既有接入模式：按 Bean 名 {primary}ChatModel 解析主模型，缺失时回退第一个
        // 【修复 2026-11-24】primary 名与回退名直接取自配置/合法 Bean 名，不再用引用反查 keyOf：
        //   server LLMConfig 把 primary 注册为 resolvable dependency，Spring 注入 Map 时会多出
        //   一个 key 为对象 toString 的条目（value 与 {primary}ChatModel 同一实例），引用反查
        //   会先命中该条目导致 primaryName 变成 toString 串。
        String configured = modelProperties.getPrimary() == null ? "" : modelProperties.getPrimary().trim();
        ChatModel model = configured.isEmpty() ? null : chatModels.get(configured + "ChatModel");
        String resolvedPrimaryName;
        if (model != null) {
            resolvedPrimaryName = configured;
        } else {
            // 回退第一个合法注册条目（key 以 ChatModel 结尾；排除 resolvable dependency 的 toString key）
            Map.Entry<String, ChatModel> first = chatModels.entrySet().stream()
                    .filter(e -> e.getKey().endsWith("ChatModel"))
                    .findFirst()
                    .orElse(null);
            model = first == null ? null : first.getValue();
            resolvedPrimaryName = first == null ? null : beanToModelName(first.getKey());
        }
        this.chatModel = model;
        this.primaryName = resolvedPrimaryName;
    }

    /**
     * 【新增 2026-11-30】暴露解析后的主模型，供 ReverseAnalysisService 复用同一解析逻辑
     * （primary 解析与回退逻辑只实现一份，避免两处漂移）；无模型时返回 null。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    public ChatModel primaryChatModel() {
        return chatModel;
    }

    /**
     * 【新增 2026-11-30】按模型名取已注册 ChatModel（供 ReverseAnalysisService 选低温条目），
     * 未注册返回 null。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    ChatModel chatModelByName(String name) {
        return name == null || name.isBlank() ? null : chatModels.get(name.trim() + "ChatModel");
    }

    /**
     * 逆向结构问答：模型先调工具查数再回答，返回中文结果与本轮工具调用记录。
     *
     * @param jobId    逆向作业 ID
     * @param question 用户问题
     * @return 问答结果；任何失败都不抛异常，content 为友好错误文案且 insufficientEvidence=true
     */
    public ReverseChatResult ask(Long jobId, String question) {
        // 旧签名委托新签名保默认（不指定模型=主模型），既有调用方无需改动
        return ask(jobId, question, null);
    }

    /**
     * 【新增 2026-11-24】逆向结构问答（支持指定模型）。
     * 功能：modelName 空/null=主模型；指定模型未注册或本地 Ollama 无此模型时回退主模型，
     * 并在回答文案开头说明回退原因；防编造机制（system prompt/工具审计/insufficientEvidence）
     * 与模型选择无关，任意模型均走同一套。
     * 原代码：public ReverseChatResult ask(Long jobId, String question)，固定用主模型。
     * 问题：前端无法选择本地模型（如低温条目/其他已拉取模型），本地多模型能力闲置。
     * @param jobId     逆向作业 ID
     * @param question  用户问题
     * @param modelName 指定模型名（spring.ai.models[].name），可空
     * @return 问答结果（model 字段回显实际使用模型）；任何失败都不抛异常
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    public ReverseChatResult ask(Long jobId, String question, String modelName) {
        List<ReverseToolCall> collected = reverseAgentTools.beginRound();
        try {
            if (jobId == null || question == null || question.isBlank()) {
                return buildResult(collected, "提问失败：请提供逆向作业 ID 与问题内容。", true, null);
            }
            StringBuilder notice = new StringBuilder();
            Resolved resolved = resolveClient(modelName, notice);
            if (resolved == null) {
                return buildResult(collected,
                        "提问失败：当前未配置可用的对话模型（请检查 spring.ai.models 与 spring.ai.primary 配置）。", true, null);
            }
            ChatClient.ChatClientRequestSpec spec = resolved.client().prompt()
                    .system(SYSTEM_PROMPT)
                    .user("【逆向作业ID】" + jobId + "\n【问题】" + question)
                    .tools(reverseAgentTools);
            ChatOptions options = options(resolved.model());
            if (options != null) {
                spec = spec.options(options);
            }
            String content = spec.call().content();
            if (content == null || content.isBlank()) {
                content = "模型未返回有效内容（思考型模型可能把输出额度耗在思考链上），请重试。";
            }
            // 回退说明置于回答正文之前，让用户知道实际模型与请求不一致的原因
            if (notice.length() > 0) {
                content = notice + "\n\n" + content;
            }
            // insufficientEvidence = 本轮无任何工具调用
            return buildResult(collected, content.trim(), collected.isEmpty(), resolved.name());
        } catch (Exception e) {
            log.error("逆向问答失败: jobId={}, model={}", jobId, modelName, e);
            return buildResult(collected,
                    "抱歉，本次逆向问答失败：" + brief(e) + "。请稍后重试，或检查模型服务是否可用。", true,
                    requestedName(modelName));
        } finally {
            reverseAgentTools.endRound();
        }
    }

    /**
     * 【新增 2026-11-24】列出可选对话模型（GET /reverse/models 数据源）。
     * 功能：以 spring.ai.models[] 配置为唯一事实来源列出模型名（Bean 存在才输出），
     * 标注 primary；Ollama 类型与本地 /api/tags 实际列表比对 available 与 sizeBytes
     * （:latest 归一化）；远程类型（dashscope/openai）本地无法比对，available 恒 true；
     * 按模型名排序。
     * 【修复 2026-11-24】改为按配置清单输出：
     *   原代码：遍历注入的 chatModels keySet 提取模型名。
     *   问题：1) Spring AI 自动配置注册的 ollamaChatModel/openAiChatModel 也注入 Map，
     *            混入无关条目；2) primary 经 registerResolvableDependency 注入 Map 时
     *            多出 key 为对象 toString 的条目，被当作模型名输出且 primary 标记错位。
     *   修复：注入 ReverseModelProperties（spring.ai 同源配置绑定），只输出配置声明的模型。
     * @return 模型信息列表（按名排序）；Ollama 不可达时 Ollama 类型 available=false 不抛异常
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    public List<ReverseModelInfo> listModels() {
        Map<String, Long> ollamaSizes = ollamaSizes();
        List<ReverseModelInfo> result = new ArrayList<>();
        for (ReverseModelProperties.ModelEntry entry : modelProperties.getModels()) {
            String name = entry.getName();
            if (name == null || name.isBlank()
                    || !chatModels.containsKey(name.trim() + "ChatModel")) {
                // 配置了但 Bean 未注册（如 dashscope 缺 api-key 被 LLMConfig 跳过）→ 不输出
                continue;
            }
            String model = name.trim();
            ChatModel chatModel = chatModels.get(model + "ChatModel");
            Long sizeBytes = null;
            boolean available;
            if (chatModel.getDefaultOptions() instanceof OllamaChatOptions opts) {
                // Ollama 类型：配置的 model 名（如 qwen35-9b）与 tags 名（qwen35-9b:latest）归一化后比对
                sizeBytes = ollamaSizes.get(normalizeModelName(opts.getModel()));
                available = sizeBytes != null;
            } else {
                // 远程类型（dashscope/openai）：本地无法比对可用性，标记可用，调用失败由 ask 兜底
                available = true;
            }
            result.add(new ReverseModelInfo(model, model.equalsIgnoreCase(primaryName), available, sizeBytes));
        }
        result.sort(Comparator.comparing(ReverseModelInfo::getName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** 解析结果：ChatClient + 实际 ChatModel + 实际模型名（回显用） */
    private record Resolved(ChatClient client, ChatModel model, String name) {
    }

    /**
     * 【新增 2026-11-24】按请求模型名解析 ChatClient（含回退与缓存）。
     * 功能：空/null=主模型；指定模型未注册，或为 Ollama 类型但本地 /api/tags 无此模型
     * （如配置了 qwen27b 但本地未拉取，选了必失败）→ 回退主模型并向 notice 追加说明；
     * ChatClient 按模型名缓存（见 clientCache 注释）。
     * @param modelName 请求的模型名，可空
     * @param notice    回退说明追加到此（空串=未回退）
     * @return 解析结果；无任何已注册模型时返回 null
     */
    private Resolved resolveClient(String modelName, StringBuilder notice) {
        String requested = requestedName(modelName);
        ChatModel model = chatModels.get(requested + "ChatModel");
        if (model != null && isMissingInOllama(model)) {
            notice.append("提示：指定模型 ").append(requested)
                    .append(" 在本地 Ollama 中不存在，已回退主模型 ").append(primaryName).append("。");
            model = null;
        }
        if (model == null) {
            if (!requested.equalsIgnoreCase(primaryName) && notice.length() == 0) {
                notice.append("提示：指定模型 ").append(requested)
                        .append(" 未注册，已回退主模型 ").append(primaryName).append("。");
            }
            model = this.chatModel;
            requested = primaryName;
        }
        if (model == null) {
            return null;
        }
        // effectively final 快照供 lambda 捕获（上方 model/requested 有重赋值）
        ChatModel resolvedModel = model;
        String resolvedName = requested;
        // 按模型名缓存避免每问重建（见 clientCache 注释）
        ChatClient client = clientCache.computeIfAbsent(resolvedName, k -> ChatClient.builder(resolvedModel).build());
        return new Resolved(client, resolvedModel, resolvedName);
    }

    /**
     * 【新增 2026-11-24】判断 Ollama 类型模型在本地 Ollama 中是否不存在。
     * 非 Ollama 类型恒 false（不参与本地比对）；Ollama 查询失败（服务不可达）时返回
     * false 不预判回退，交给调用环节报真实错误，避免误判。
     */
    private boolean isMissingInOllama(ChatModel model) {
        if (!(model.getDefaultOptions() instanceof OllamaChatOptions opts)
                || opts.getModel() == null || opts.getModel().isBlank()) {
            return false;
        }
        try {
            String target = normalizeModelName(opts.getModel());
            return ollamaApi.listModels().models().stream()
                    .noneMatch(m -> normalizeModelName(m.name()).equals(target));
        } catch (Exception e) {
            log.warn("查询 Ollama 模型列表失败，跳过本地可用性预检: {}", e.getMessage());
            return false;
        }
    }

    /** 【新增 2026-11-24】本地 Ollama 已拉取模型：归一化名 → 文件大小（字节）；查询失败返回空 Map */
    private Map<String, Long> ollamaSizes() {
        try {
            Map<String, Long> result = new HashMap<>();
            for (OllamaApi.Model m : ollamaApi.listModels().models()) {
                result.put(normalizeModelName(m.name()), m.size());
            }
            return result;
        } catch (Exception e) {
            log.warn("查询 Ollama 模型列表失败（Ollama 类型模型将标记为不可用）: {}", e.getMessage());
            return Map.of();
        }
    }

    /** 【新增 2026-11-24】ChatModel Bean 名（{name}ChatModel）转模型名；非该后缀原样返回 */
    private static String beanToModelName(String beanName) {
        return beanName != null && beanName.endsWith("ChatModel")
                ? beanName.substring(0, beanName.length() - "ChatModel".length()) : beanName;
    }

    /** 【新增 2026-11-24】模型名归一化：去空白、小写、去 :latest 后缀（Ollama 对无 tag 模型默认 :latest） */
    private static String normalizeModelName(String name) {
        return name == null ? "" : name.trim().toLowerCase().replaceAll(":latest$", "");
    }

    /** 【新增 2026-11-24】请求模型名规整：空/null=主模型名，否则 trim */
    private String requestedName(String modelName) {
        return modelName == null || modelName.isBlank() ? primaryName : modelName.trim();
    }

    /**
     * Ollama 模型的运行期 options：只放大 num_predict（思考链占额度）；温度等沿用
     * local 配置不在代码覆盖；非 Ollama 模型不设运行期 options，直接用模型默认配置。
     * 【适配 2026-11-24】改为按入参模型判断（原实现固定判断主模型字段）。
     */
    private ChatOptions options(ChatModel model) {
        if (model == null || !(model.getDefaultOptions() instanceof OllamaChatOptions)) {
            return null;
        }
        return OllamaChatOptions.builder().numPredict(NUM_PREDICT).build();
    }

    /**
     * 组装返回结果（toolCalls 为本轮实际发生的调用记录，防御性拷贝）。
     * 【适配 2026-11-24】新增 model 参数回显实际使用模型。
     */
    private ReverseChatResult buildResult(List<ReverseToolCall> collected, String content,
                                          boolean insufficientEvidence, String modelName) {
        return ReverseChatResult.builder()
                .content(content)
                .toolCalls(List.copyOf(collected))
                .insufficientEvidence(insufficientEvidence)
                .model(modelName)
                .build();
    }

    /** 异常摘要：取 message，空则退化为异常类名（避免日志/文案里出现 null） */
    private static String brief(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg;
    }
}
