package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.base.common.ErrorCode;
import com.agenthub.ai.base.entity.ModelConfigEntity;
import com.agenthub.ai.base.exception.BusinessException;
import com.agenthub.ai.base.mapper.ModelConfigMapper;
import com.agenthub.ai.llmwiki.client.LlmWikiClient;
import com.agenthub.ai.llmwiki.dto.SearchHitVO;
import com.agenthub.ai.llmwiki.dto.SearchRequest;
import com.agenthub.ai.sqlchat.dto.SqlChatStreamRequest;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * ChatSQL 自然语言 → SQL 的生成服务（SSE 编排）。
 *
 * <p>环节与事件契约见 {@code docs/superpowers/specs/2026-09-18-sqlchat-design.md} §3.4：
 * 意图理解 → 知识库检索 → SQL 生成 → 校验，事件类型
 * {@code step / sql / evidence / confidence / warning / error / done}。</p>
 *
 * <p>知识库注入策略（本轮最小闭环）：不做「表字典 / SQL 模板 / 表关系」三重检索，
 * 而是把选中范围的全库表结构直接作为上下文注入，并把注入的表作为「证据」回传，
 * 让用户看到模型到底参考了什么。完整双重知识库是下一轮工作。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
public class SqlChatNl2SqlService {

    /** 单次注入进 prompt 的表结构文本上限（字符），防止上下文爆炸 */
    private static final int SCHEMA_TEXT_MAX_CHARS = 12_000;

    /**
     * 单次注入进 prompt 的表结构文本上限（**估算 token**）。
     *
     * <p>只按字符截断在超大库上不够：同样 12,000 字符，中文字段注释多的一份 token 数会高得多
     * （实测营业库 12,000 字符 ≈ 6,134 token；注释更长时继续上升），而模型的 {@code num-ctx}
     * 是 token 单位，撞上就是 400「exceeds the available context size」。保留字符上限作为
     * 廉价的第一道闸，再用本预算兜底。</p>
     */
    private static final int SCHEMA_MAX_TOKENS = 8_000;

    /** 证据列表最多回传多少项，避免 SSE 单帧过大 */
    private static final int MAX_EVIDENCE_ITEMS = 30;

    /**
     * 知识库检索「不可用」时回给用户的提示。
     *
     * <p>必须与「检索确实没命中」区分开：后者只是没补充语义，前者意味着本应起作用的选表信号整体缺失。
     * </p>
     */
    static final String WIKI_DEGRADED_WARNING =
            "知识库检索不可用（服务未启动或报错），本次未参考业务语义；选表已退化为按表名顺序，可能选错表";

    /**
     * 流式生成的「首帧 / 增量间隔」超时，可配 {@code sqlchat.model-timeout-seconds}。
     *
     * <p>为什么必须可配：本地 CPU 推理时，光 prompt 预填就可能超过一分钟（实测 9B 模型
     * 注入 1 张表也要 &gt;120s 才吐第一个 token），固定值必然在「慢但可用」和「不可达却久等」之间二选一。</p>
     *
     * <p>默认 300s。</p>
     *
     * <p>ponytail: Reactor 的 {@code timeout()} 只取消下游订阅，拦不住 Spring AI 里
     * 阻塞式的 HTTP 调用——超时后 Ollama 仍会把这次请求跑完，占用模型的并发槽位。
     * 升级路径：换用可真正取消的异步 transport（或走 Ollama 的 /api/chat 自己管流）。</p>
     */
    private static final long DEFAULT_MODEL_TIMEOUT_SECONDS = 300;

    /** 意图理解是短调用，单独给更短的超时，避免它拖住整条链路 */
    private static final long INTENT_TIMEOUT_SECONDS = 60;

    /** 模型服务可达性预检超时 */
    private static final Duration PREFLIGHT_TIMEOUT = Duration.ofSeconds(3);

    private static final String INTENT_SYSTEM_PROMPT = """
            你是数据分析助手。请用一句中文概括用户问题要查询什么（不超过 60 字），
            只输出这一句话，不要解释、不要标点以外的额外内容。""";

    private static final String SQL_SYSTEM_PROMPT = """
            你是一位资深数据分析师，负责把业务人员的自然语言问题翻译成可执行 SQL。
            硬性要求：
            1. 只输出一条 SELECT（或 WITH ... SELECT）查询，禁止写操作、DDL 与多语句拼接；
            2. 只能使用给定表结构中存在的表和字段，不确定时不要臆造字段名；
            2.1 表结构里的表名已带库名（`库.表`，例如 gray.sa_db_smtemplate），请原样使用；
                跨库查询时也必须写成 `库.表`，不要只写裸表名；
            3. 明细查询请带上合理的 LIMIT，聚合结果本身很小的除外；
            4. 只输出 SQL 本身，不要解释、不要注释、不要 markdown 代码围栏；
            5. 例外：若问题问的是「库级元数据」（整库有多少张表、各表有多少行、都有哪些表等），
               直接查 information_schema.tables，用 table_schema 过滤到给定库名。
               **绝对不要给 information_schema 加库名前缀**——写成 gray.information_schema.tables
               数据库会报 Catalog 'gray' doesn't exist，必须是 information_schema.tables。
               正确的例子：
               SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'gray'""";

    /**
     * 两阶段选表的「表定位器」提示词。
     * <p>只给模型看候选表的「表名 + 列数 + 注释」，不让它看完整 DDL：大库（营业库 8,701 张表）
     * 下完整 schema 放不进去，而表名清单本身也放不进去，所以只能先检索缩到 top-K 再让它挑。</p>
     */
    private static final String TABLE_SELECT_SYSTEM_PROMPT = """
            你是数据库表定位器。根据用户问题，从「候选表」中选出最可能包含答案的表。
            硬性要求：
            1. 只输出表名，一行一个，最多 %d 个；
            2. 不要解释、不要编号、不要 Markdown、不要代码围栏；
            3. 只能从候选表里选，不得臆造表名；
            4. 若确实没有一张相关，只输出 NONE。""";

    private final Map<String, ChatModel> chatModels;
    private final SqlChatDatasourceService datasourceService;
    private final SqlChatJdbcService jdbcService;
    private final SqlChatSqlValidator validator;
    private final LlmWikiClient wikiClient;
    private final SqlChatTaskStore store;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** spring.ai.primary 指定的主模型 Bean 名（不含 ChatModel 后缀），可能为空 */
    private final String primaryModelName;

    /** ChatSQL 专用模型 Bean 名（{@code sqlchat.model}），为空则直接用主模型 */
    private final String sqlchatModelName;

    /** Ollama 服务地址，用于调用前的可达性预检 */
    private final String ollamaBaseUrl;

    /** 生成阶段超时（秒） */
    private final long modelTimeoutSeconds;

    /** SSE 连接上限，需大于单次生成的最大耗时 */
    private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;

    /** 是否启用知识库语义补充（{@code sqlchat.wiki.enabled}） */
    private final boolean wikiEnabled;

    /** 知识库空间名（{@code sqlchat.wiki.space}）；llm-wiki 按空间隔离，本模块固定查一个空间 */
    private final String wikiSpace;

    /** 知识库检索条数（{@code sqlchat.wiki.top-k}） */
    private final int wikiTopK;

    /** 拼进 prompt 的语义文本上限（{@code sqlchat.wiki.context-max-chars}） */
    private final int wikiContextMaxChars;

    /** 是否启用「先由模型定位表、再只发命中表」的两阶段选表（{@code sqlchat.table-select.enabled}） */
    private final boolean tableSelectEnabled;

    /** 交给模型挑选的候选表上限（{@code sqlchat.table-select.top-k}） */
    private final int tableSelectTopK;

    /** 模型最多可以挑几张（{@code sqlchat.table-select.max-pick}） */
    private final int tableSelectMaxPick;

    /** 表定位这步的独立超时：它只是「从 30 个表名里挑几个」，不该拖住整次生成 */
    private static final long TABLE_SELECT_TIMEOUT_SECONDS = 60;

    public SqlChatNl2SqlService(Map<String, ChatModel> chatModels,
                                SqlChatDatasourceService datasourceService,
                                SqlChatJdbcService jdbcService,
                                SqlChatSqlValidator validator,
                                LlmWikiClient wikiClient,
                                SqlChatTaskStore store,
                                @Value("${spring.ai.primary:}") String primaryModelName,
                                @Value("${sqlchat.model:}") String sqlchatModelName,
                                @Value("${spring.ai.ollama.base-url:}") String ollamaBaseUrl,
                                @Value("${sqlchat.model-timeout-seconds:" + DEFAULT_MODEL_TIMEOUT_SECONDS + "}")
                                long modelTimeoutSeconds,
                                @Value("${sqlchat.wiki.enabled:false}") boolean wikiEnabled,
                                @Value("${sqlchat.wiki.space:dbschema}") String wikiSpace,
                                @Value("${sqlchat.wiki.top-k:5}") int wikiTopK,
                                @Value("${sqlchat.wiki.context-max-chars:1800}") int wikiContextMaxChars,
                                @Value("${sqlchat.table-select.enabled:true}") boolean tableSelectEnabled,
                                @Value("${sqlchat.table-select.top-k:30}") int tableSelectTopK,
                                @Value("${sqlchat.table-select.max-pick:5}") int tableSelectMaxPick) {
        this.chatModels = chatModels;
        this.datasourceService = datasourceService;
        this.jdbcService = jdbcService;
        this.validator = validator;
        this.wikiClient = wikiClient;
        this.store = store;
        this.primaryModelName = primaryModelName;
        this.sqlchatModelName = sqlchatModelName == null ? "" : sqlchatModelName.trim();
        this.ollamaBaseUrl = ollamaBaseUrl;
        this.modelTimeoutSeconds = modelTimeoutSeconds <= 0 ? DEFAULT_MODEL_TIMEOUT_SECONDS : modelTimeoutSeconds;
        this.wikiEnabled = wikiEnabled;
        this.wikiSpace = wikiSpace == null ? "" : wikiSpace.trim();
        this.wikiTopK = wikiTopK <= 0 ? 5 : wikiTopK;
        this.wikiContextMaxChars = wikiContextMaxChars <= 0 ? 1800 : wikiContextMaxChars;
        this.tableSelectEnabled = tableSelectEnabled;
        this.tableSelectTopK = tableSelectTopK <= 0 ? 30 : tableSelectTopK;
        this.tableSelectMaxPick = tableSelectMaxPick <= 0 ? 5 : tableSelectMaxPick;
    }

    /**
     * 建立/续接一次生成的 SSE 连接。
     *
     * <p>三种走向，全部由前端带来的 {@code taskId} 决定：</p>
     * <ol>
     *   <li>任务还在内存里跑 → 重放已有事件 + 继续收实时事件（刷新页面走这条）；</li>
     *   <li>任务只在库里（已结束 / 服务重启过）→ 重放事件后关闭连接；</li>
     *   <li>库里内存里都没有 → 新起一个任务。</li>
     * </ol>
     *
     * <p><b>客户端断开不再中止生成</b>：断开只是少一个订阅者。要继续跑、要能续接，
     * 就不能把任务寿命绑在连接上。想停请显式调 {@code POST /sqlchat/task/{id}/cancel}。</p>
     *
     * <p>实际工作在公共线程池里跑——不能用 Spring MVC 的请求线程，
     * 否则流式模型调用会把 Tomcat 工作线程占满。</p>
     */
    public SseEmitter stream(SqlChatStreamRequest req) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        String taskId = req.getTaskId();
        if (taskId == null || taskId.isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "taskId 不能为空");
        }

        SqlChatTaskStore.ChatTask running = store.get(taskId);
        if (running != null) {
            store.attach(running, emitter);
            return emitter;
        }
        if (store.replayPersisted(emitter, taskId)) {
            return emitter;
        }

        SqlChatTaskStore.ChatTask task = store.create(taskId, req);
        store.attach(task, emitter);
        executor.submit(() -> {
            try {
                run(req, task);
                if (task.isCancelled()) {
                    store.publish(task, event("error").put("message", "已手动停止生成"));
                }
            } catch (BusinessException e) {
                log.warn("ChatSQL 流程业务异常: {}", e.getMessage());
                store.publish(task, event("error").put("message", e.getMessage()));
            } catch (Exception e) {
                log.error("ChatSQL 流程异常", e);
                store.publish(task, event("error").put("message", "生成失败: " + e.getMessage()));
            } finally {
                store.finish(task);
            }
        });
        return emitter;
    }

    /** 显式取消（前端「停止」按钮）；任务不在跑时返回 false */
    public boolean cancel(String taskId) {
        return store.cancel(taskId);
    }

    /**
     * 未显式指定模型时实际会用的模型 Bean 名。
     *
     * <p>给「模型目录」接口用，让前端下拉的默认项与真实生效的模型一致——
     * 否则用户看到的是 ollama 模型名、实际跑的是另一个，等于没选。</p>
     */
    public String defaultModelName() {
        return sqlchatModelName.isBlank() ? primaryModelName : sqlchatModelName;
    }

    // ==================== 主流程 ====================

    private void run(SqlChatStreamRequest req, SqlChatTaskStore.ChatTask task) {
        if (req.getDatasourceId() == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "datasourceId 不能为空");
        }
        if (req.getQuestion() == null || req.getQuestion().isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "question 不能为空");
        }

        SqlChatDatasource ds = datasourceService.requireById(req.getDatasourceId());
        Set<String> only = SqlChatJdbcService.parseTableKeys(req.getTables());
        SqlChatSchemaVO schema = jdbcService.readSchema(ds, splitCsv(req.getDatabases()), only);
        if (schema.getTables().isEmpty()) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR,
                    "未读取到任何表结构，请先在「表结构」抽屉里确认数据源与注入范围");
        }
        log.info("ChatSQL 开始生成: taskId={}, datasourceId={}, 库={}, 注入表数={}, model={}",
                task.taskId(), ds.getId(), schema.getDatabases(), schema.getTables().size(), req.getModel());

        // ---- 前置：模型服务可达性 ----
        // 必须先探活：Spring AI 对连接失败会走重试退避，期间一个 SSE 事件都发不出，
        // 用户会长时间停在「处理中」而看不到任何错误。
        preflightModelService();

        // ---- 环节 1：意图理解 ----
        store.publish(task, step("intent", "start"));
        String intent = deriveIntent(req.getQuestion(), task);
        store.publish(task, step("intent", "done", intent));

        // ---- 环节 2：知识库检索（注入范围即证据；wiki 只补充业务语义，不提供可查询的表） ----
        store.publish(task, step("retrieve", "start"));
        WikiRetrieval wiki = retrieveWiki(req.getQuestion());
        List<SearchHitVO> wikiHits = wiki.hits();
        String wikiText = wikiContext(wikiHits);
        // 先算「实际注入哪几张表」，证据与注入范围必须一致：
        // 大库（如营业库 8,701 张表）里若按原始顺序取前 30 张做证据，用户看到的是一堆没进 prompt 的表。
        // 两阶段选表：检索排序 → 模型从 top-K 候选里定位 → 只把命中表（+补位表）交给 SQL 生成。
        List<SqlChatSchemaVO.Table> ranked =
                TableSelector.rank(req.getQuestion(), intent, wikiHits, schema.getTables());
        TablePick pick = selectTablesByModel(ranked, req.getQuestion(), req);
        SchemaText schemaText = buildSchemaText(pick.ordered());
        List<Map<String, Object>> evidence = new ArrayList<>(buildEvidence(schemaText.tables()));
        evidence.addAll(wikiEvidence(wikiHits));
        store.publish(task, event("evidence").put("items", evidence));
        if (wiki.degraded()) {
            // 「服务不可达」与「确实没命中」都会让 wikiHits 为空，但后果完全不同：中文提问除 wiki 外
            // 没有别的语义信号，选表会退化成按表名取前 N。不提示的话用户会以为结果可信（真实发生过）。
            store.publish(task, event("warning").put("message", WIKI_DEGRADED_WARNING));
        }
        store.publish(task, step("retrieve", "done",
                "候选 " + schema.getTables().size() + " 张表"
                        + (pick.pickedCount() > 0 ? "，模型定位 " + pick.pickedCount() + " 张" : "")
                        + "，已注入 " + schemaText.includedTables() + " 张（"
                        + String.join("、", tableNames(schemaText.tables(), 8))
                        + (schemaText.includedTables() > 8 ? " 等" : "") + "）"
                        + (wikiHits.isEmpty() ? "" : "，另参考 " + wikiHits.size() + " 条业务语义")));

        // ---- 环节 3：SQL 生成 ----
        store.publish(task, step("generate", "start"));
        if (TableSelector.noSignal(schema.getTables())) {
            // 只选到空库时不要把"能生成但必然查空"的 SQL 当正常结果返回
            store.publish(task, event("warning")
                    .put("message", "所选库中没有任何有数据的表，生成结果很可能不可执行"));
        }
        String sql = generateSql(req, schemaText, schema, wikiText, !wikiHits.isEmpty(), task);
        // 纠正在生成阶段（而不是只靠执行边界）：让卡片上显示的就是可执行的版本，
        // 用户「复制」出来的也能直接跑。执行边界还会再做一次同样的纠正（见 SqlChatController）。
        String corrected = stripInvalidCatalogPrefix(sql);
        if (!corrected.equals(sql)) {
            log.info("ChatSQL 自动纠正错误的 catalog 前缀: taskId={}", task.taskId());
            store.publish(task, event("warning").put("message",
                    "已自动纠正 SQL 里多余的库名前缀（MySQL/OceanBase 不支持"
                            + "库名.information_schema 这种三段式限定）"));
            sql = corrected;
        }
        store.publish(task, step("generate", "done", sql.isBlank() ? "未生成有效 SQL" : "已生成 SQL"));
        // 用户点了「停止」：拿到的只是半截 SQL，不要再去校验并报成功
        if (task.isCancelled()) {
            return;
        }

        // ---- 环节 4：校验 ----
        store.publish(task, step("validate", "start"));
        if (sql.isBlank()) {
            // 设计文档 §5：SQL 为空属于独立分支，不能报成「只读校验不通过」——那是两种完全不同的故障
            String msg = "未生成有效 SQL，请重试或换一种问法（模型可能只输出了思考过程）";
            store.publish(task, event("warning").put("message", msg));
            store.publish(task, step("validate", "done", msg));
            store.publish(task, confidence(0.2, "low", "模型未输出 SQL 内容"));
            store.publish(task, event("done"));
            return;
        }
        SqlChatSqlValidator.Result result = validator.validate(sql);
        if (!result.readOnly()) {
            String msg = "生成的 SQL 未通过只读校验（" + result.reason() + "），已禁用执行";
            store.publish(task, event("warning").put("message", msg));
            store.publish(task, step("validate", "done", msg));
            store.publish(task, confidence(0.2, "low", "未通过只读校验：" + result.reason()));
        } else {
            if (result.reason() != null) {
                store.publish(task, event("warning").put("message", result.reason()));
            }
            // information_schema 不在注入范围内，但「库级元数据」类问题本来就该查它
            // （见 SQL_SYSTEM_PROMPT 第 5 条）。这时再报「引用了未注入的表」并扣置信度是误伤。
            Set<String> unknown = sql.toLowerCase(Locale.ROOT).contains("information_schema")
                    ? Set.of()
                    : unknownTables(result.tables(), schema);
            if (!unknown.isEmpty()) {
                store.publish(task, event("warning")
                        .put("message", "SQL 引用了未注入的表：" + String.join("、", unknown)));
            }
            Score score = score(result, schema, unknown, schemaText.truncated());
            if (wiki.degraded()) {
                // 只让原因可见，不动分值：降级可能整批选错表，用户必须能看出这次结果不可信
                score = new Score(score.value(), score.level(),
                        score.reason() + "；知识库降级，未参考业务语义");
            }
            store.publish(task, confidence(score.value(), score.level(), score.reason()));
            store.publish(task, step("validate", "done",
                    "语法与只读校验通过" + (result.parsed() ? "" : "（降级校验）")));
        }

        store.publish(task, event("done"));
    }

    // ==================== 各环节实现 ====================

    /**
     * 模型服务可达性预检（3 秒内出结论）。
     *
     * <p>只对 Ollama 类模型探 Ollama 端口：OpenAI / DashScope 走各自端点，
     * 拿 Ollama 的连通性去否决它们会误判。</p>
     */
    private void preflightModelService() {
        if (ollamaBaseUrl == null || ollamaBaseUrl.isBlank()) {
            return;
        }
        ChatModel model = resolveModel(null);
        if (!isOllama(model)) {
            return;
        }
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(PREFLIGHT_TIMEOUT).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(ollamaBaseUrl + "/api/tags"))
                    .timeout(PREFLIGHT_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<Void> resp = client.send(request, HttpResponse.BodyHandlers.discarding());
            if (resp.statusCode() >= 500) {
                throw new BusinessException(ErrorCode.MODEL_ERROR, "模型服务返回 HTTP " + resp.statusCode());
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.MODEL_ERROR,
                    "模型服务不可达: " + ollamaBaseUrl + "（" + brief(e) + "）");
        }
    }

    /**
     * 意图理解：一次极短的非流式调用；失败则退化为原文，不阻断主流程。
     */
    private String deriveIntent(String question, SqlChatTaskStore.ChatTask task) {
        try {
            ChatModel model = resolveModel(null);
            String text = CompletableFuture
                    .supplyAsync(() -> text(model.call(prompt(model,
                            new SystemMessage(INTENT_SYSTEM_PROMPT),
                            new UserMessage(question)))), executor)
                    .orTimeout(INTENT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();
            if (text != null && !text.isBlank()) {
                return text.trim();
            }
        } catch (Exception e) {
            log.warn("ChatSQL 意图理解失败，退化为原文: {}", e.getMessage());
            store.publish(task, event("warning").put("message", "意图理解失败（" + brief(e) + "），已跳过该环节"));
        }
        return question.length() > 60 ? question.substring(0, 60) + "..." : question;
    }

    /**
     * 表结构超预算被截断时的提示文案。
     *
     * <p>必须按「本次到底有没有 wiki 命中」分叉：0 命中时还声称「已按知识库命中把相关表顶到前面」，
     * 会让人误信一个按表名顺序的退化选择 —— 实测因此产出过引用臆造列名的 SQL（Unknown column）。</p>
     */
    static String truncationWarningMessage(int includedTables, boolean wikiHit) {
        return "表结构过多，仅注入前 " + includedTables + " 张表"
                + (wikiHit
                ? "（已按知识库命中把相关表顶到前面，但仍可能遗漏）"
                : "（本次知识库未命中，按表名顺序选取，很可能遗漏相关表）")
                + "，建议在「表结构」抽屉里收敛范围，否则可能选错表";
    }

    /**
     * SQL 生成：流式调用，逐片推 {@code sql} 事件。
     */
    private String generateSql(SqlChatStreamRequest req, SchemaText st, SqlChatSchemaVO schema, String wikiText,
                               boolean wikiHit, SqlChatTaskStore.ChatTask task) {
        if (st.truncated()) {
            store.publish(task, event("warning")
                    .put("message", truncationWarningMessage(st.includedTables(), wikiHit)));
        }
        // 知识库语义只做「帮助读懂提问」，必须显式声明它不能作为可查询的表，
        // 否则模型会把 wiki 里的历史库表名（GRAY / ICDPUB）写进 SQL，必然查不到。
        String wikiBlock = wikiText.isBlank() ? "" : """

                【业务语义参考】（来自内部知识库，仅用于理解业务术语与口径；
                其中出现的表名属于其他历史库，禁止写进 SQL，可查询的表只有上面【表结构】里的。）
                %s
                """.formatted(wikiText);
        String prompt = """
                【数据库类型】%s
                【库名】%s

                【表结构】
                %s%s
                【用户问题】
                %s
                """.formatted("MYSQL", schema.getDatabaseName(), st.text(), wikiBlock, req.getQuestion());

        ChatModel model = resolveModel(req.getModel());
        Prompt sqlPrompt = prompt(model, new SystemMessage(SQL_SYSTEM_PROMPT), new UserMessage(prompt));
        StringBuilder out = new StringBuilder();
        // 输出退化（把同一片段无限重复）时的独立掐断信号：与小模型 temperature 偏高强相关。
        // 用独立 Sink 而不是 task.cancel()，免得被误报成「已手动停止生成」。
        Sinks.Empty<Void> overflow = Sinks.empty();
        try {
            // Spring AI 1.1 起 ChatModel 自身继承 StreamingChatModel 并提供 stream(Prompt) 默认实现，
            // 不能再写 `instanceof StreamingChatModel`（编译器判定为密封类型的禁止子类型）
            model.stream(sqlPrompt)
                    .doOnNext(chunk -> {
                        String delta = text(chunk);
                        if (!delta.isEmpty()) {
                            // 累积完整文本，同时逐片推给前端
                            out.append(delta);
                            store.publish(task, event("sql").put("delta", delta));
                            if (out.length() > SqlChatSqlValidator.MAX_SQL_CHARS) {
                                overflow.tryEmitEmpty();
                            }
                        }
                    })
                    // 关键：取消信号接进 Reactor，用户点「停止」时能立刻取消上游订阅，
                    // 否则 ollama 的 HTTP 请求会把整段生成跑完（实测后端已放弃，ollama 仍占 GPU 859s）。
                    // 用 takeUntilOther 而不是 takeWhile：prefill 阶段一个 chunk 都没有，
                    // takeWhile 要等首个 chunk 才能评估，掐不断正在进行的预填。
                    .takeUntilOther(Mono.firstWithSignal(task.cancelSignal(), overflow.asMono()))
                    .timeout(Duration.ofSeconds(modelTimeoutSeconds))
                    .blockLast();
        } catch (Exception e) {
            if (out.length() > 0) {
                // 已经推了部分内容，不能重来，否则前端会看到重复 SQL
                log.error("ChatSQL SQL 流式生成中断", e);
                throw new BusinessException(ErrorCode.MODEL_ERROR, "SQL 生成中断: " + brief(e));
            }
            if (isTimeout(e)) {
                // 超时说明模型服务无响应或该模型在慢硬件上跑不动，不要再退化成一次性调用重新等一遍
                throw new BusinessException(ErrorCode.MODEL_ERROR,
                        "模型 " + modelTimeoutSeconds + " 秒内无输出，请确认模型服务可用"
                                + "（慢硬件可调大 sqlchat.model-timeout-seconds）");
            }
            // 首帧即失败：可能该模型不支持流式，退化为一次性调用
            // ponytail: 这是一次性阻塞调用，客户端中途断开无法取消；只在流式首帧失败时才走到，
            //  且此时本来就已经异常，暂不为它做可中断改造。
            log.warn("ChatSQL 流式生成不可用，回退一次性调用: {}", e.getMessage());
            try {
                String whole = text(model.call(sqlPrompt));
                if (!whole.isEmpty()) {
                    out.append(whole);
                    store.publish(task, event("sql").put("delta", whole));
                }
            } catch (Exception e2) {
                log.error("ChatSQL SQL 生成失败", e2);
                throw new BusinessException(ErrorCode.MODEL_ERROR, "SQL 生成失败: " + brief(e2));
            }
        }
        if (out.length() > SqlChatSqlValidator.MAX_SQL_CHARS) {
            // 不把这段垃圾当 SQL 交给用户，也不落进卡片：直接判为「未生成有效 SQL」
            store.publish(task, event("warning").put("message",
                    "模型输出退化：连续输出 " + out.length() + " 字符仍不成句（把同一片段重复下去），已中途丢弃。"
                            + "多由模型温度过高触发，可重试；稳定复现请调低该模型的 temperature"));
            return "";
        }
        return extractSql(out.toString());
    }

    /**
     * 组装 Prompt，并对 Ollama 模型关掉「思考链」。
     *
     * <p>为什么要关：NL→SQL 是「读表结构 → 直接出 SQL」的活，不需要长篇推理；而思考链会计入
     * {@code num_predict} 配额。实测同一个问题（qwen35-9b）：</p>
     * <ul>
     *   <li>{@code think=true}：48s，思考链 6056 字，且配额一满 {@code content} 就是空的——
     *       前端表现为「未生成有效 SQL」，这正是之前生成时好时坏的根因；</li>
     *   <li>{@code think=false}：冷启 11.9s / 热 2.5s，直接给出正确 SQL。</li>
     * </ul>
     *
     * <p>只对 Ollama 施加该选项：{@code think} 是 Ollama 私有的请求字段，塞给 DashScope / OpenAI
     * 的模型没有意义。非思考型模型收到 {@code think=false} 也是无操作，不会报错。</p>
     */
    private Prompt prompt(ChatModel model, Message... messages) {
        List<Message> list = List.of(messages);
        if (!isOllama(model)) {
            return new Prompt(list);
        }
        return new Prompt(list, OllamaChatOptions.builder().disableThinking().build());
    }

    /**
     * 判断模型是否走 Ollama。
     *
     * <p>不能用 {@code getClass().getSimpleName()} 判断：{@code LLMConfig} 给 Ollama 模型套了一层
     * {@code LoggingChatModel} 包装，类名里没有 "ollama"，据此判断会静默失效——
     * 「思考链开关透传」与「模型可达性预检」都踩过这个坑。改看默认选项的实际类型，
     * 包装层会把 {@code getDefaultOptions()} 透传出来。</p>
     */
    private static boolean isOllama(ChatModel model) {
        return model != null && model.getDefaultOptions() instanceof OllamaChatOptions;
    }

    /**
     * 两阶段选表（阶段二）：先检索排序取 top-K 候选，再让模型从**候选**里挑 1..N 张。
     *
     * <p>为什么不能直接把全部表名交给模型：营业库 8,701 张表光表名清单就约 35 万字符
     * （≈10 万 token），只是把「上下文超长」换了个位置。所以必须先用
     * {@link TableSelector}（wiki 命中 + 问句词元 + 有数据）缩到 top-K，再让模型做语义复核。</p>
     *
     * <p>失败/未启用一律回退到纯检索排序，绝不阻断生成；模型返回的表名会与候选做严格比对，
     * 臆造的名字直接丢弃。</p>
     */
    private TablePick selectTablesByModel(List<SqlChatSchemaVO.Table> ranked, String question,
                                          SqlChatStreamRequest req) {
        if (!tableSelectEnabled || ranked.size() <= 1) {
            return new TablePick(ranked, 0);
        }
        List<SqlChatSchemaVO.Table> candidates = ranked.stream().limit(tableSelectTopK).toList();
        StringBuilder catalog = new StringBuilder();
        for (SqlChatSchemaVO.Table t : candidates) {
            String comment = (t.getComment() == null || t.getComment().isBlank())
                    ? "" : "，" + collapse(t.getComment());
            String line = "- " + SqlChatJdbcService.qualify(t.getDatabase(), t.getName())
                    + "（" + t.getColumns().size() + " 列" + comment + "）\n";
            // 候选目录本身也要封顶，避免注释特别长时把定位 prompt 撑大
            if (catalog.length() + line.length() > 3_000) {
                break;
            }
            catalog.append(line);
        }
        String user = "【候选表】\n" + catalog + "\n【用户问题】\n" + question;
        try {
            ChatModel model = resolveModel(req.getModel());
            Prompt selectPrompt = prompt(model,
                    new SystemMessage(TABLE_SELECT_SYSTEM_PROMPT.formatted(tableSelectMaxPick)),
                    new UserMessage(user));
            // 必须带超时：阻塞式 call() 在冷启动/模型卡住时会无限等，把整次生成拖死
            String out = CompletableFuture
                    .supplyAsync(() -> text(model.call(selectPrompt)), executor)
                    .get(TABLE_SELECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            List<SqlChatSchemaVO.Table> picked = parsePickedTables(out, candidates, tableSelectMaxPick);
            if (picked.isEmpty()) {
                log.info("ChatSQL 表定位未返回有效表名，回退检索排序: out={}",
                        out == null ? "null" : out.substring(0, Math.min(120, out.length())));
                return new TablePick(ranked, 0);
            }
            List<SqlChatSchemaVO.Table> ordered = new ArrayList<>(picked);
            for (SqlChatSchemaVO.Table t : ranked) {
                if (!ordered.contains(t)) {
                    ordered.add(t);
                }
            }
            log.info("ChatSQL 表定位: 候选 {} 张 → 模型选中 {} 张 [{}]",
                    ranked.size(), picked.size(),
                    picked.stream().map(SqlChatSchemaVO.Table::getName).collect(Collectors.joining(",")));
            return new TablePick(ordered, picked.size());
        } catch (Exception e) {
            log.warn("ChatSQL 表定位失败，回退检索排序: {}", e.getMessage());
            return new TablePick(ranked, 0);
        }
    }

    /**
     * 宽松解析模型输出：容忍编号、列表符号、引号、代码围栏、库名前缀、大小写差异。
     * <p>只接受候选里真实存在的表名（按名字或 {@code 库.表} 匹配），避免模型臆造。</p>
     */
    static List<SqlChatSchemaVO.Table> parsePickedTables(
            String out, List<SqlChatSchemaVO.Table> candidates, int maxPick) {
        if (out == null || out.isBlank()) {
            return List.of();
        }
        Map<String, SqlChatSchemaVO.Table> byName = new LinkedHashMap<>();
        for (SqlChatSchemaVO.Table t : candidates) {
            byName.putIfAbsent(t.getName().toLowerCase(Locale.ROOT), t);
            byName.putIfAbsent(
                    SqlChatJdbcService.qualify(t.getDatabase(), t.getName()).toLowerCase(Locale.ROOT), t);
        }
        List<SqlChatSchemaVO.Table> picked = new ArrayList<>();
        for (String raw : out.split("\\R")) {
            String line = raw.trim()
                    .replaceAll("^[-*\\s`\"'\\d.]+", "")
                    .replaceAll("[`\"'，,。;；]+$", "")
                    .trim();
            if (line.isEmpty() || "NONE".equalsIgnoreCase(line)) {
                continue;
            }
            String key = line.toLowerCase(Locale.ROOT);
            SqlChatSchemaVO.Table t = byName.get(key);
            if (t == null) {
                int dot = key.lastIndexOf('.');
                if (dot >= 0) {
                    t = byName.get(key.substring(dot + 1));
                }
            }
            if (t != null && !picked.contains(t)) {
                picked.add(t);
            }
            if (picked.size() >= maxPick) {
                break;
            }
        }
        return picked;
    }

    /**
     * 组装表结构文本：按给定优先级填充，直到字符/估算 token 预算用尽。
     *
     * <p>顺序由 {@link #selectTablesByModel} 决定（模型定位在前、检索排序补位）——截断是按顺序切的，
     * 不排序就会把真正要用的表切掉（2026-10-09 实测：全库注入被字母序截断，
     * {@code sa_db_smtemplate} 没进 prompt，模型只好挑一张不相干的表并臆造字段）。</p>
     */
    private SchemaText buildSchemaText(List<SqlChatSchemaVO.Table> ordered) {
        StringBuilder sb = new StringBuilder();
        List<SqlChatSchemaVO.Table> includedTables = new ArrayList<>();
        int tokens = 0;
        boolean truncated = false;
        // 入参顺序即优先级：模型定位出来的表在前，其余按检索排序补位
        for (SqlChatSchemaVO.Table t : ordered) {
            String block = renderTable(t);
            // 第一张表无论多大都要保留，否则 schema 为空会让模型完全失去依据
            boolean first = includedTables.isEmpty();
            if (!first && (sb.length() + block.length() > SCHEMA_TEXT_MAX_CHARS
                    || tokens + estimateTokens(block) > SCHEMA_MAX_TOKENS)) {
                truncated = true;
                break;
            }
            sb.append(block);
            tokens += estimateTokens(block);
            includedTables.add(t);
        }
        return new SchemaText(sb.toString(), truncated, includedTables.size(), includedTables);
    }

    /**
     * 粗略估算 token 数：CJK 按 1 token/字，其余按 1 token/4 字符。
     * <p>对 qwen 分词器偏保守（宁可少塞一点表，也不要撞 400）。</p>
     */
    private static int estimateTokens(String s) {
        int cjk = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                cjk++;
            }
        }
        return cjk + (s.length() - cjk) / 4;
    }

    /**
     * 渲染单张表为便于模型阅读的文本块；表名带库名（{@code 库.表}），跨库时可直接照抄。
     */
    private String renderTable(SqlChatSchemaVO.Table t) {
        StringBuilder sb = new StringBuilder();
        sb.append("表 ").append(SqlChatJdbcService.qualify(t.getDatabase(), t.getName()));
        if (t.getComment() != null) {
            sb.append("（").append(t.getComment()).append("）");
        }
        sb.append('\n');
        for (SqlChatSchemaVO.Column c : t.getColumns()) {
            sb.append("  - ").append(c.getName()).append(' ').append(c.getType());
            if (Boolean.TRUE.equals(c.getIsPrimaryKey())) {
                sb.append(" PK");
            }
            if (c.getComment() != null) {
                sb.append(' ').append(c.getComment());
            }
            sb.append('\n');
        }
        sb.append('\n');
        return sb.toString();
    }

    /**
     * 把**实际注入 prompt** 的表作为「系统自动维护」的知识库证据回传。
     *
     * <p>必须用 {@link SchemaText#tables()} 而不是 schema 全量：大库（营业库 8,701 张表）里
     * 全量前 30 张与真正注入的十几张通常完全不重叠，用户会在卡片上看到没被参考的表。</p>
     */
    private List<Map<String, Object>> buildEvidence(List<SqlChatSchemaVO.Table> tables) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (SqlChatSchemaVO.Table t : tables) {
            if (items.size() >= MAX_EVIDENCE_ITEMS) {
                break;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", "table");
            item.put("name", t.getName());
            item.put("detail", t.getColumns().size() + " 个字段"
                    + (t.getComment() == null ? "" : " · " + t.getComment()));
            item.put("source", "auto");
            items.add(item);
        }
        return items;
    }

    /**
     * 检索知识库（llm-wiki）取业务语义片段。
     *
     * <p>未开启、空间未配置、服务不可达、检索为空——一律返回空列表**静默降级**：
     * 知识库只是 prompt 的补充，绝不能让它的故障阻断 SQL 生成。</p>
     */
    WikiRetrieval retrieveWiki(String question) {
        if (!wikiEnabled || wikiSpace.isBlank() || question == null || question.isBlank()) {
            // 未启用/未配置属于「本来就不该有信号」，不是故障
            return WikiRetrieval.noHits();
        }
        try {
            List<SearchHitVO> hits = wikiClient.search(wikiSpace, new SearchRequest(question, wikiTopK, null));
            return new WikiRetrieval(hits == null ? List.of() : hits, false);
        } catch (Exception e) {
            log.warn("ChatSQL 知识库检索失败（降级为不使用知识库，选表将退化为按表名顺序）: {}", e.getMessage());
            return WikiRetrieval.unavailable();
        }
    }

    /**
     * 知识库检索结果。
     *
     * @param hits     命中的业务语义条目
     * @param degraded 是否「不可用」（服务未启动/报错）——与「确实没命中」是两件事，必须能分辨
     */
    record WikiRetrieval(List<SearchHitVO> hits, boolean degraded) {

        /** 本来就没有信号（未启用 / 未配置 / 问题为空），不是故障 */
        static WikiRetrieval noHits() {
            return new WikiRetrieval(List.of(), false);
        }

        /** 服务不可用（未启动 / 报错），与「确实没命中」区分开 */
        static WikiRetrieval unavailable() {
            return new WikiRetrieval(List.of(), true);
        }
    }

    /**
     * 把检索结果拼成注入 prompt 的【业务语义参考】文本；无命中时返回空串。
     */
    private String wikiContext(List<SearchHitVO> hits) {
        if (hits == null || hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (SearchHitVO h : hits) {
            String name = (h.title() == null || h.title().isBlank()) ? h.path() : h.title();
            String line = "- " + name + "：" + collapse(h.content()) + "\n";
            if (sb.length() + line.length() > wikiContextMaxChars) {
                break;
            }
            sb.append(line);
        }
        return sb.toString();
    }

    /**
     * 把知识库检索命中的业务语义作为证据回传，{@code source=wiki} 以便前端与自动注入的表区分。
     */
    private List<Map<String, Object>> wikiEvidence(List<SearchHitVO> hits) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (SearchHitVO h : hits) {
            if (items.size() >= MAX_EVIDENCE_ITEMS) {
                break;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", "wiki");
            item.put("name", (h.title() == null || h.title().isBlank()) ? h.path() : h.title());
            item.put("detail", collapse(h.content()));
            item.put("source", "wiki");
            items.add(item);
        }
        return items;
    }

    /** 把片段压成单行，避免大段换行撑爆 prompt 与 SSE 单帧。 */
    private static String collapse(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > 300 ? one.substring(0, 300) + "..." : one;
    }

    /**
     * 计算置信度：确定性规则，不用模型自评（模型自评普遍虚高）。
     */
    private Score score(SqlChatSqlValidator.Result result, SqlChatSchemaVO schema, Set<String> unknown,
                        boolean truncated) {
        double score = 0.5;
        List<String> reasons = new ArrayList<>();
        reasons.add("基础 0.5");

        if (result.readOnly()) {
            score += 0.25;
            reasons.add("只读校验通过 +0.25");
        }
        if (result.parsed()) {
            score += 0.05;
            reasons.add("语法解析通过 +0.05");
        }
        if (!result.tables().isEmpty()) {
            if (unknown.isEmpty()) {
                score += 0.15;
                reasons.add("引用表均在注入范围内 +0.15");
            } else {
                score -= 0.1;
                reasons.add("引用了未注入的表 -0.10");
            }
        }
        if (schema.getTables().isEmpty()) {
            score -= 0.2;
            reasons.add("未注入任何表结构 -0.20");
        }
        // 截断意味着「问题真正要的那张表可能压根没进 prompt」，此时语法/只读全过也说明不了
        // 选对了表（实测撞过：表被切掉 → 挑了张不相干的 → 编造字段）。必须把分数压到 medium 以下。
        if (truncated) {
            score -= 0.15;
            reasons.add("表结构被截断，可能遗漏相关表 -0.15");
        }

        score = Math.max(0, Math.min(1, score));
        String level = score >= 0.85 ? "high" : score >= 0.65 ? "medium" : "low";
        return new Score(score, level, String.join("；", reasons));
    }

    /**
     * 去掉 {@code information_schema} 前多余的库/目录限定符。
     *
     * <p>模型很爱写 {@code gray.information_schema.tables}（被【库名】骗着加了限定符），
     * 而 MySQL/OceanBase 里 {@code 库.表} 已经是「schema.table」，再加一层会变成
     * {@code catalog.schema.table}，catalog 只能是 {@code def}，于是报
     * {@code Catalog 'gray' doesn't exist}。这种前缀在任何情况下都不是合法写法，直接删掉。</p>
     *
     * <p>不做「库名是否匹配」的限制：任何标识符加在 {@code information_schema} 前都是错的，
     * 而且执行边界上不一定拿得到库名。前视约束排除字符串字面量与已知标识符内部，
     * 避免误伤 {@code WHERE note = 'gray.information_schema.tables'} 这类字面量。</p>
     *
     * <p>public 是因为执行边界（{@code SqlChatController.execute}）也要用同一条规则兜住历史 SQL；
     * 不放在校验器里是为了不把「SQL 文本改写」混进只读校验的职责。</p>
     */
    public static String stripInvalidCatalogPrefix(String sql) {
        if (sql == null || sql.isBlank()) {
            return sql;
        }
        return sql.replaceAll(
                "(?i)(?<!['\"\\w])`?[A-Za-z_][A-Za-z0-9_$]*`?\\s*\\.\\s*information_schema\\s*\\.\\s*",
                "information_schema.");
    }

    /**
     * 解析模型返回内容里的 SQL：去掉 markdown 围栏与前后多余空行。
     */
    static String extractSql(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.startsWith("```")) {
            int firstLineEnd = s.indexOf('\n');
            if (firstLineEnd > 0) {
                s = s.substring(firstLineEnd + 1);
            }
            int fence = s.lastIndexOf("```");
            if (fence >= 0) {
                s = s.substring(0, fence);
            }
            s = s.trim();
        }
        return s;
    }

    /**
     * 逗号分隔参数 -> 去空列表（库名保持原大小写，交由 JdbcService 归一化）。
     */
    private static List<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : csv.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * 找出 SQL 里引用了但不在注入范围内的表。
     *
     * <p>多库场景下同一个表既可能被写成裸表名也可能写成 {@code 库.表}，两种都算已知，
     * 否则跨库 SQL 会被误判成「引用了未注入的表」而白扣置信度。</p>
     */
    Set<String> unknownTables(Set<String> referenced, SqlChatSchemaVO schema) {
        Set<String> known = new LinkedHashSet<>();
        for (SqlChatSchemaVO.Table t : schema.getTables()) {
            if (t.getName() == null) {
                continue;
            }
            known.add(t.getName().toLowerCase(Locale.ROOT));
            known.add(SqlChatJdbcService.qualify(t.getDatabase(), t.getName()).toLowerCase(Locale.ROOT));
        }
        Set<String> unknown = new LinkedHashSet<>();
        for (String t : referenced) {
            if (t != null && !known.contains(t.toLowerCase(Locale.ROOT))) {
                unknown.add(t);
            }
        }
        return unknown;
    }

    private List<String> tableNames(SqlChatSchemaVO schema, int limit) {
        return schema.getTables().stream()
                .limit(limit)
                .map(SqlChatSchemaVO.Table::getName)
                .toList();
    }

    /** 同上，供「实际注入的表」使用 */
    private List<String> tableNames(List<SqlChatSchemaVO.Table> tables, int limit) {
        return tables.stream()
                .limit(limit)
                .map(SqlChatSchemaVO.Table::getName)
                .toList();
    }

    /**
     * 【新增 2026-12-08】模型配置管理（tb_model_config）只读访问 + 网络 API 模型缓存。
     * 为什么字段注入：本类有手动 new 的单测（SqlChatNl2SqlServiceTest），改构造函数会破坏
     * 测试编译；字段注入下单测环境为 null，网络解析自动跳过、行为与原版一致。
     * 缓存 key=配置签名（model|baseUrl|apiKey），配置修改后签名变化自动重建（复用
     * ReverseAgentService.networkCache 同款策略）。
     * 原代码：无此字段（网络 API 模型名解析不到 Bean，被静默回退默认模型）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    @Autowired(required = false)
    private ModelConfigMapper modelConfigMapper;

    /** 【新增 2026-12-08】网络 API 模型缓存：key=配置签名（model|baseUrl|apiKey） */
    private final ConcurrentHashMap<String, ChatModel> networkModelCache = new ConcurrentHashMap<>();

    /**
     * 按 Bean 名解析模型。
     *
     * <p>顺序：请求指定的 Bean 名 → {@code sqlchat.model} → {@code spring.ai.primary} → 任意一个。</p>
     *
     * <p>为什么中间要插一层 {@code sqlchat.model}：前端模型下拉列的是 **ollama 模型名**
     * （如 {@code qwen35-9b:latest}），不是 Spring 的 Bean 名，永远匹配不上，于是每次都掉到
     * 全局主模型（温度 0.7，会输出退化——实测把同一片段重复成 73KB）。这一层让本模块能用
     * 自己的低温度模型条目，而不必去改全局的 {@code spring.ai.primary}。</p>
     *
     * <p>包级可见是为了单测能直接钉住整条链路（前端下拉现在给的就是 Bean 名）。</p>
     *
     * <p>【新增 2026-12-08】网络 API 模型解析：请求名不是已注册 Bean 名时，先按模型名匹配
     * tb_model_config 启用的网络 API 配置（model_type ∈ {openai, network} 且 is_active=1 且
     * base_url 非空，精确或 :latest 归一化匹配），命中则用 OpenAI 兼容模式动态创建模型
     * （走配置的 baseUrl/apiKey）；未命中才走原回退链路。
     * 原代码：requested 匹配不到 Bean 名直接 log.debug 后回退，网络模型被静默换成默认模型。
     * 问题：模型配置管理配置的网络 API 模型在归因分析智能体选了也无效（静默回退）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    ChatModel resolveModel(String requested) {
        if (requested != null && !requested.isBlank()) {
            ChatModel m = chatModels.get(requested + "ChatModel");
            if (m != null) {
                return m;
            }
            // 【新增 2026-12-08】Bean 未命中 → 尝试网络 API 配置匹配（见方法注释）
            ChatModel network = resolveNetworkModel(requested);
            if (network != null) {
                return network;
            }
            log.debug("ChatSQL 请求的模型 '{}' 不是已注册的 Bean 名，按配置回退", requested);
        }
        if (sqlchatModelName != null && !sqlchatModelName.isBlank()) {
            ChatModel m = chatModels.get(sqlchatModelName + "ChatModel");
            if (m != null) {
                return m;
            }
            log.warn("ChatSQL 配置的 sqlchat.model='{}' 未找到对应模型，回退主模型 {}", sqlchatModelName, primaryModelName);
        }
        if (primaryModelName != null && !primaryModelName.isBlank()) {
            ChatModel m = chatModels.get(primaryModelName + "ChatModel");
            if (m != null) {
                return m;
            }
        }
        return chatModels.values().stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.MODEL_ERROR,
                        "没有可用的 ChatModel，请检查 spring.ai.models 配置"));
    }

    /**
     * 【新增 2026-12-08】按模型名匹配 tb_model_config 启用的网络 API 配置并解析 ChatModel。
     * 匹配规则与 ReverseAgentService 一致：model_name 精确或 :latest 归一化相等；
     * 查询失败/未命中返回 null（调用方回退原链路），不抛异常阻塞问答。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    private ChatModel resolveNetworkModel(String requested) {
        if (modelConfigMapper == null || requested == null || requested.isBlank()) {
            return null;
        }
        try {
            List<ModelConfigEntity> cfgs = modelConfigMapper.selectList(new LambdaQueryWrapper<ModelConfigEntity>()
                    .in(ModelConfigEntity::getModelType, "openai", "network")
                    .eq(ModelConfigEntity::getIsActive, 1)
                    .isNotNull(ModelConfigEntity::getBaseUrl)
                    .ne(ModelConfigEntity::getBaseUrl, "")
                    .isNotNull(ModelConfigEntity::getModelName)
                    .ne(ModelConfigEntity::getModelName, "")
                    .orderByAsc(ModelConfigEntity::getId));
            String target = normalizeNetworkName(requested);
            ModelConfigEntity hit = cfgs.stream()
                    .filter(c -> c.getModelName().equals(requested)
                            || normalizeNetworkName(c.getModelName()).equals(target))
                    .findFirst()
                    .orElse(null);
            if (hit == null) {
                return null;
            }
            String key = hit.getModelName() + "|" + hit.getBaseUrl() + "|" + hit.getApiKey();
            ChatModel model = networkModelCache.computeIfAbsent(key, k -> buildNetworkModel(hit));
            log.info("ChatSQL 使用网络 API 模型: {} @ {}", hit.getModelName(), hit.getBaseUrl());
            return model;
        } catch (Exception e) {
            log.warn("解析网络 API 配置失败（tb_model_config），回退本地模型: {}", e.getMessage());
            return null;
        }
    }

    /** 【新增 2026-12-08】网络模型名归一化：去空白、小写、去 :latest 后缀 */
    private static String normalizeNetworkName(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT).replaceAll(":latest$", "");
    }

    /**
     * 【新增 2026-12-08】用 OpenAI 兼容模式创建 ChatModel（复用 ReverseAgentService
     * .buildNetworkChatModel 已验证写法：baseUrl 直接用配置值，completionsPath 固定
     * /chat/completions；apiKey 为空时用 "ollama" 占位满足 OpenAiApi 非空要求）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    private ChatModel buildNetworkModel(ModelConfigEntity cfg) {
        OpenAiApi.Builder apiBuilder = OpenAiApi.builder()
                .apiKey(cfg.getApiKey() == null || cfg.getApiKey().isBlank() ? "ollama" : cfg.getApiKey())
                .baseUrl(cfg.getBaseUrl());
        apiBuilder.completionsPath("/chat/completions");
        return OpenAiChatModel.builder()
                .openAiApi(apiBuilder.build())
                .defaultOptions(OpenAiChatOptions.builder().model(cfg.getModelName()).build())
                .build();
    }

    private String text(ChatResponse resp) {
        if (resp == null || resp.getResult() == null || resp.getResult().getOutput() == null) {
            return "";
        }
        String t = resp.getResult().getOutput().getText();
        return t == null ? "" : t;
    }

    /**
     * 取最内层异常的消息，用于回给前端的简短提示（避免整段堆栈）。
     */
    private String brief(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String m = root.getMessage();
        if (m == null || m.isBlank()) {
            return root.getClass().getSimpleName();
        }
        return m.length() > 100 ? m.substring(0, 100) : m;
    }

    /**
     * 判断异常链里是否含超时，用于区分「模型不可达」与「模型不支持流式」。
     */
    private boolean isTimeout(Throwable e) {
        Throwable cur = e;
        while (cur != null) {
            if (cur instanceof TimeoutException) {
                return true;
            }
            if (cur.getCause() == cur) {
                break;
            }
            cur = cur.getCause();
        }
        return false;
    }

    // ==================== 事件构造 ====================

    /**
     * 可链式 {@code put} 的事件体。
     *
     * <p>不能用 {@code LinkedHashMap} 链式调用：{@code Map#put} 返回的是「被覆盖的旧值」而不是 map
     * 本身，{@code event("x").put("a",1).put("b",2)} 会在第二个 put 上抛 NPE。</p>
     */
    private static final class Event extends LinkedHashMap<String, Object> {

        @Override
        public Event put(String key, Object value) {
            super.put(key, value);
            return this;
        }
    }

    private static Event event(String type) {
        Event e = new Event();
        e.put("type", type);
        return e;
    }

    private static Event step(String step, String status) {
        return event("step").put("step", step).put("status", status);
    }

    private static Event step(String step, String status, String content) {
        return step(step, status).put("content", content);
    }

    private static Event confidence(double value, String level, String reason) {
        return event("confidence")
                .put("value", Math.round(value * 1000) / 1000.0)
                .put("level", level)
                .put("reason", reason);
    }

    /** 表结构文本与截断状态；{@code tables} 为**实际注入 prompt** 的表（证据与提示文案据此保持一致） */
    private record SchemaText(String text, boolean truncated, int includedTables,
                              List<SqlChatSchemaVO.Table> tables) {
    }

    /** 两阶段选表结果：{@code ordered} 为注入优先级；{@code pickedCount=0} 表示未使用模型定位 */
    private record TablePick(List<SqlChatSchemaVO.Table> ordered, int pickedCount) {
    }

    /** 置信度计算结果 */
    private record Score(double value, String level, String reason) {
    }
}
