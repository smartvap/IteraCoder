package com.agenthub.ai.reverse.agent;

import com.agenthub.ai.reverse.config.ReverseModelProperties;
import com.agenthub.ai.reverse.dto.ReverseChatResult;
import com.agenthub.ai.reverse.dto.ReverseModelInfo;
import com.agenthub.ai.reverse.entity.NetworkModelConfigEntity;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import com.agenthub.ai.reverse.mapper.NetworkModelConfigMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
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
 * <p>【新增 2026-12-08】网络 API 支持：从 tb_model_config（server 模型配置管理表，reverse
 * 自建 NetworkModelConfigMapper 只读映射）读取启用的网络 API 配置（model_type=openai/network
 * 且 is_active=1 且 base_url 非空），用 OpenAI 兼容模式（baseUrl+apiKey）动态创建
 * OpenAiChatModel；{@code @Tool} 工具调用由 Spring AI ToolCallingManager 原生支持，实测正常。
 * 优先级：显式模型名匹配网络配置 → 该配置；未指定模型名且存在启用网络配置 → 默认走网络 API
 * （listModels 同步把网络条目标为 primary，前端逆向页自动选中）；未命中/未配置 → 回退
 * 本地 Ollama（行为不变）。OpenAI 兼容 ChatModel 按配置签名（model|baseUrl|apiKey）缓存，
 * 配置修改后签名变化自动重建。</p>
 *
 * <p>异常处理：任何环节失败（模型不可达、超时、配置缺失等）都不向上抛异常，
 * 返回友好错误文案 + insufficientEvidence=true，避免 500。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-12-08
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

    /**
     * 【新增 2026-12-08】模型网络 API 配置只读访问（tb_model_config，server 模型配置管理的存储）。
     * 为什么 reverse 自建 Mapper：reverse 是被 server 依赖的独立模块，不能反向 import
     * server 的 ModelConfigMapper（模块 pom 的 ApiResponse 自建先例同理解耦）。
     */
    private final NetworkModelConfigMapper networkConfigMapper;

    /**
     * 【新增 2026-12-08】网络 API 模型缓存：key=配置签名（model|baseUrl|apiKey）。
     * 为什么按签名缓存：OpenAiChatModel 构建有固定开销（WebClient 等）；配置在运行期可被
     * 用户修改，签名缓存保证修改后自动按新配置重建，旧条目自然淘汰（量级为配置修改次数）。
     */
    private final ConcurrentHashMap<String, NetworkEntry> networkCache = new ConcurrentHashMap<>();

    /** 【新增 2026-12-08】网络 API 模型缓存条目：ChatClient + 其 ChatModel（options 判断用） */
    private record NetworkEntry(ChatClient client, ChatModel model) {
    }

    public ReverseAgentService(Map<String, ChatModel> chatModels,
                               ReverseAgentTools reverseAgentTools,
                               OllamaApi ollamaApi,
                               ReverseModelProperties modelProperties,
                               NetworkModelConfigMapper networkConfigMapper) {
        this.chatModels = chatModels;
        this.reverseAgentTools = reverseAgentTools;
        this.ollamaApi = ollamaApi;
        this.modelProperties = modelProperties;
        this.networkConfigMapper = networkConfigMapper;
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
     * 功能：modelName 空/null=默认模型（【修改 2026-12-08】有启用的网络 API 配置时默认走
     * 网络 API，见 resolveClient/resolveNetworkClient；未配置网络 API 时=本地主模型，行为不变）；
     * 指定模型匹配网络 API 配置 → 用 OpenAI 兼容模式调用；未匹配且未注册或本地 Ollama 无此模型
     * 时回退主模型，并在回答文案开头说明回退原因；防编造机制（system prompt/工具审计/
     * insufficientEvidence）与模型选择无关，任意模型均走同一套。
     * 原代码：public ReverseChatResult ask(Long jobId, String question)，固定用主模型。
     * 问题：前端无法选择本地模型（如低温条目/其他已拉取模型），本地多模型能力闲置。
     * @param jobId     逆向作业 ID
     * @param question  用户问题
     * @param modelName 指定模型名（spring.ai.models[].name 或网络 API 配置的 model_name），可空
     * @return 问答结果（model 字段回显实际使用模型）；任何失败都不抛异常
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    public ReverseChatResult ask(Long jobId, String question, String modelName) {
        // 【修改 2026-12-08】委托带工具回调的新签名（传 null=无实时回调，行为不变），
        // 供流式端点 /reverse/chat/stream 复用同一问答链路。
        // 原代码：直接包含 ask 主体（beginRound() 不带回调）。
        return ask(jobId, question, modelName, null);
    }

    /**
     * 【新增 2026-12-08】逆向结构问答（支持工具调用实时回调，流式端点数据源）。
     * 功能：与 {@link #ask(Long, String, String)} 完全同一链路（网络 API 优先+回退本地、
     * 防编造机制、异常兜底），仅新增：每次工具调用完成时实时回调 toolListener，
     * 供 SSE 端点推送「正在调用某工具」进度事件；回调异常已在 ReverseAgentTools 内吞掉。
     * 原代码：无此重载（工具调用只能随最终结果一次性返回，无法实时推送进度）。
     * @param jobId        逆向作业 ID
     * @param question     用户问题
     * @param modelName    指定模型名，可空
     * @param toolListener 工具调用实时回调，可 null
     * @return 问答结果（与同步版字段一致）；任何失败都不抛异常
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    public ReverseChatResult ask(Long jobId, String question, String modelName,
                                 java.util.function.Consumer<ReverseToolCall> toolListener) {
        // 【修改 2026-12-08】beginRound 按需绑定实时回调（null=原行为）
        // 原代码：List<ReverseToolCall> collected = reverseAgentTools.beginRound();
        List<ReverseToolCall> collected = toolListener == null
                ? reverseAgentTools.beginRound()
                : reverseAgentTools.beginRound(toolListener);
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
        // 【新增 2026-12-08】启用的网络 API 配置：存在时默认模型改为网络配置（primary 标记迁移到
        // 网络条目，前端逆向页按 primary&&available 自动选中），本地条目全部不标 primary
        List<NetworkModelConfigEntity> networkConfigs = activeNetworkConfigs();
        boolean networkPrimary = !networkConfigs.isEmpty();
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
            // 【修改 2026-12-08】primary 标记：网络配置存在时本地条目不再标 primary
            // 原代码：result.add(new ReverseModelInfo(model, model.equalsIgnoreCase(primaryName), available, sizeBytes));
            // 问题：模型配置管理配置的网络 API 永远不会成为逆向问答默认模型（前端按 primary&&available
            //       自动选中），配置后问答仍走本地模型，网络 API 配置不生效。
            result.add(new ReverseModelInfo(model,
                    !networkPrimary && model.equalsIgnoreCase(primaryName), available, sizeBytes));
        }
        // 【新增 2026-12-08】追加 tb_model_config 启用的网络 API 模型（available 恒 true，
        // 可用性由 ask 异常兜底；第一条标 primary 作为默认模型）；未配置网络 API 时无追加条目，
        // 本地 primary 标记与原行为一致（回退场景：删除配置后前端自动选回本地主模型）
        for (int i = 0; i < networkConfigs.size(); i++) {
            NetworkModelConfigEntity cfg = networkConfigs.get(i);
            result.add(new ReverseModelInfo(cfg.getModelName(), i == 0, true, null));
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
     * 【新增 2026-12-08】网络 API 优先：先按模型名匹配 tb_model_config 启用的网络 API 配置
     * （空模型名=默认取第一条启用配置；显式名=精确或 :latest 归一化匹配），命中则用 OpenAI
     * 兼容模式创建模型；未命中/未配置网络 API → 走下方原本地流程（行为不变）。
     * 原代码：直接从 chatModels 按 {name}ChatModel Bean 解析，网络 API 配置无法参与问答。
     * @param modelName 请求的模型名，可空
     * @param notice    回退说明追加到此（空串=未回退）
     * @return 解析结果；无任何已注册模型时返回 null
     */
    private Resolved resolveClient(String modelName, StringBuilder notice) {
        // 【新增 2026-12-08】tb_model_config 网络 API 配置优先（见方法注释）
        Resolved network = resolveNetworkClient(modelName);
        if (network != null) {
            return network;
        }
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

    /**
     * 【新增 2026-12-08】按请求模型名解析网络 API 模型（tb_model_config）。
     * 功能：空/null=第一条启用配置（默认模型，有网络配置时默认走网络 API）；显式模型名=
     * model_name 精确或 :latest 归一化匹配；未命中返回 null（调用方回退本地流程）。
     * 查询条件：model_type ∈ {openai, network} 且 is_active=1 且 base_url 非空，id 升序。
     * 查询失败不抛异常（返回 null 回退本地），避免配置表异常阻塞问答。
     */
    private Resolved resolveNetworkClient(String modelName) {
        try {
            NetworkModelConfigEntity cfg = modelName == null || modelName.isBlank()
                    ? firstActiveNetworkConfig()
                    : networkConfigByName(modelName.trim());
            if (cfg == null) {
                return null;
            }
            String key = cfg.getModelName() + "|" + cfg.getBaseUrl() + "|" + cfg.getApiKey();
            NetworkEntry entry = networkCache.computeIfAbsent(key, k -> {
                ChatModel model = buildNetworkChatModel(cfg);
                return new NetworkEntry(ChatClient.builder(model).build(), model);
            });
            log.info("逆向问答使用网络 API 模型: {} @ {}", cfg.getModelName(), cfg.getBaseUrl());
            return new Resolved(entry.client(), entry.model(), cfg.getModelName());
        } catch (Exception e) {
            log.warn("解析网络 API 配置失败，回退本地模型: {}", e.getMessage());
            return null;
        }
    }

    /** 【新增 2026-12-08】第一条启用的网络 API 配置（id 升序，默认模型）；无则 null */
    private NetworkModelConfigEntity firstActiveNetworkConfig() {
        List<NetworkModelConfigEntity> list = activeNetworkConfigs();
        return list.isEmpty() ? null : list.get(0);
    }

    /** 【新增 2026-12-08】按模型名匹配启用的网络 API 配置（精确或 :latest 归一化）；无则 null */
    private NetworkModelConfigEntity networkConfigByName(String modelName) {
        String target = normalizeModelName(modelName);
        for (NetworkModelConfigEntity cfg : activeNetworkConfigs()) {
            String cfgName = normalizeModelName(cfg.getModelName());
            if (cfg.getModelName().equals(modelName) || (!cfgName.isEmpty() && cfgName.equals(target))) {
                return cfg;
            }
        }
        return null;
    }

    /** 【新增 2026-12-08】全部启用的网络 API 配置（id 升序）；查询失败返回空列表（回退本地） */
    private List<NetworkModelConfigEntity> activeNetworkConfigs() {
        try {
            return networkConfigMapper.selectList(new LambdaQueryWrapper<NetworkModelConfigEntity>()
                    .in(NetworkModelConfigEntity::getModelType, "openai", "network")
                    .eq(NetworkModelConfigEntity::getIsActive, 1)
                    .isNotNull(NetworkModelConfigEntity::getBaseUrl)
                    .ne(NetworkModelConfigEntity::getBaseUrl, "")
                    .isNotNull(NetworkModelConfigEntity::getModelName)
                    .ne(NetworkModelConfigEntity::getModelName, "")
                    .orderByAsc(NetworkModelConfigEntity::getId));
        } catch (Exception e) {
            log.warn("查询模型网络 API 配置失败（tb_model_config）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 【新增 2026-12-08】用 OpenAI 兼容模式创建 ChatModel（复用 ChatController.findChatClient
     * 已验证的动态创建写法：OpenAiApi.builder + OpenAiChatModel.builder + completionsPath）。
     * baseUrl 直接使用配置值（如 http://localhost:11434/v1），completionsPath 固定
     * /chat/completions → 实际请求 {baseUrl}/chat/completions；apiKey 为空（本地 Ollama 等
     * 免密场景）时用 "ollama" 占位（OpenAiApi 要求非空 apiKey 构造请求头）。
     */
    private ChatModel buildNetworkChatModel(NetworkModelConfigEntity cfg) {
        OpenAiApi.Builder apiBuilder = OpenAiApi.builder()
                .apiKey(cfg.getApiKey() == null || cfg.getApiKey().isBlank() ? "ollama" : cfg.getApiKey())
                .baseUrl(cfg.getBaseUrl());
        apiBuilder.completionsPath("/chat/completions");
        return OpenAiChatModel.builder()
                .openAiApi(apiBuilder.build())
                .defaultOptions(OpenAiChatOptions.builder().model(cfg.getModelName()).build())
                .build();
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
