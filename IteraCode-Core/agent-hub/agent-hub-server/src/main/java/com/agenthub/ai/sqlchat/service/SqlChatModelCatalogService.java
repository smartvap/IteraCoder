package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.base.config.ModelConfigProperties;
import com.agenthub.ai.base.entity.ModelConfigEntity;
import com.agenthub.ai.base.mapper.ModelConfigMapper;
import com.agenthub.ai.sqlchat.vo.SqlChatModelCatalogVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ChatSQL 可用模型目录：只列「确实能用」的模型。
 *
 * <p>为什么不能照抄 {@code spring.ai.models} 全部条目：配置里允许存在跑不起来的条目——
 * 实测本机 6 条里有 4 条不可用：{@code qwen27b}/{@code ornith-9b} 根本没装进 ollama，
 * {@code qwen-max} 的 dashscope key 是模板占位符，{@code openai-gpt4} 没有 OPENAI_API_KEY。
 * 全列出来等于让用户随机踩空。</p>
 *
 * <p>三重判据，任一不过就不展示：</p>
 * <ol>
 *   <li><b>Bean 存在</b>——{@code LLMConfig.registerModelBeans()} 会跳过 name 为空、未知 type、
 *       key 未配置（空或含 {@code $}）的条目；没建出 Bean 的选了也解析不到；</li>
 *   <li><b>ollama 已安装</b>——Bean 存在不代表模型存在，{@code type=ollama} 的底层模型
 *       必须能在 {@code /api/tags} 里找到；</li>
 *   <li><b>云端 key 是真配的</b>——{@code sk-your-dashscope-api-key-here} 这种模板值能通过
 *       LLMConfig 的检查（不含 {@code $}）却调不通，这里额外挡掉。</li>
 * </ol>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
public class SqlChatModelCatalogService {

    /** 模板占位 key 的前缀（yml 里写的示例值），能通过 LLMConfig 的检查但调不通 */
    private static final String PLACEHOLDER_KEY_PREFIX = "sk-your";

    /**
     * 云端 key 的最小可信长度。
     *
     * <p>本机实测 {@code OPENAI_API_KEY} 被设成了一个 10 字符的值，能通过 LLMConfig 的
     * 「非空且不含 $」检查，于是一个必然 401 的模型照样出现在下拉里。这里加一道底线：
     * 主流云厂商的 key 都远长于 20 字符。</p>
     *
     * <p>ponytail: 这是长度启发式，不是真校验——判不出「串长但无效」的 key（那需要真发一次请求）。
     * 若某家网关用短 key，把这里的下限调小或改成白名单。</p>
     */
    private static final int MIN_CLOUD_KEY_LENGTH = 20;

    private static final Duration TAGS_TIMEOUT = Duration.ofSeconds(3);

    private final ModelConfigProperties props;
    private final ApplicationContext applicationContext;
    private final SqlChatNl2SqlService nl2SqlService;
    private final String ollamaBaseUrl;
    private final ObjectMapper json = new ObjectMapper();

    /**
     * 【新增 2026-12-08】模型配置管理（tb_model_config）只读访问，用于合并用户配置的网络 API 模型。
     * 为什么用字段注入而不改构造函数：本类有手动 new 的单测（SqlChatModelCatalogServiceTest），
     * 改构造函数签名会破坏既有测试编译；字段注入下单测环境该字段为 null，合并逻辑自动跳过。
     * 原代码：无此字段（模型目录只来自 spring.ai.models，tb_model_config 配置的网络 API
     *       模型永远不会出现在归因分析智能体模型下拉）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    @Autowired(required = false)
    private ModelConfigMapper modelConfigMapper;

    public SqlChatModelCatalogService(ModelConfigProperties props,
                                      ApplicationContext applicationContext,
                                      SqlChatNl2SqlService nl2SqlService,
                                      @Value("${spring.ai.ollama.base-url:}") String ollamaBaseUrl) {
        this.props = props;
        this.applicationContext = applicationContext;
        this.nl2SqlService = nl2SqlService;
        this.ollamaBaseUrl = ollamaBaseUrl == null ? "" : ollamaBaseUrl;
    }

    /** 构建目录：已按可用性过滤 */
    public SqlChatModelCatalogVO catalog() {
        Set<String> installed = installedOllamaModels();
        String globalDashScopeKey = props.getDashscope() == null ? null : props.getDashscope().getApiKey();
        String globalOpenAiKey = props.getOpenai() == null ? null : props.getOpenai().getApiKey();

        List<SqlChatModelCatalogVO.ModelItem> items = new ArrayList<>();
        List<ModelConfigProperties.ModelConfig> configured = props.getModels() == null ? List.of() : props.getModels();
        for (ModelConfigProperties.ModelConfig mc : configured) {
            if (!beanRegistered(mc.getName())) {
                continue;
            }
            if (!usable(mc, installed, globalDashScopeKey, globalOpenAiKey)) {
                continue;
            }
            SqlChatModelCatalogVO.ModelItem item = new SqlChatModelCatalogVO.ModelItem();
            item.setName(mc.getName());
            item.setModel(mc.getModel());
            item.setType(mc.getType());
            item.setTemperature(mc.getTemperature());
            items.add(item);
        }

        // 【新增 2026-12-08】合并模型配置管理（tb_model_config）中启用的网络 API 模型：
        // 原代码：目录只来自 spring.ai.models 的 Bean 条目。
        // 问题：用户在模型配置管理配置的网络 API 模型（model_type=openai/network 且 is_active=1）
        //       永远不出现在归因分析智能体（/sql-chat → SqlChatView）模型下拉，配置无处选用。
        // 说明：条目 name=model_name（与 /sqlchat/stream 的 model 参数及
        //       SqlChatNl2SqlService.resolveModel 的网络模型解析约定一致）；同名去重；
        //       查询失败只告警不阻断（网络模型缺失时目录行为与原版一致）。
        appendNetworkConfigs(items);

        SqlChatModelCatalogVO vo = new SqlChatModelCatalogVO();
        vo.setModels(items);
        vo.setDefaultModel(pickDefault(items));
        return vo;
    }

    /**
     * 【新增 2026-12-08】把 tb_model_config 启用的网络 API 模型追加进目录（见 catalog 注释）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    private void appendNetworkConfigs(List<SqlChatModelCatalogVO.ModelItem> items) {
        if (modelConfigMapper == null) {
            return;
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
            for (ModelConfigEntity cfg : cfgs) {
                boolean exists = items.stream().anyMatch(i -> i.getName().equals(cfg.getModelName()));
                if (exists) {
                    continue;
                }
                SqlChatModelCatalogVO.ModelItem item = new SqlChatModelCatalogVO.ModelItem();
                item.setName(cfg.getModelName());
                item.setModel(cfg.getModelName());
                item.setType("network");
                item.setTemperature(cfg.getTemperature() == null ? 0.7 : cfg.getTemperature());
                items.add(item);
            }
        } catch (Exception e) {
            log.warn("合并模型配置管理(tb_model_config)的网络 API 模型失败: {}", e.getMessage());
        }
    }

    // ==================== 判据 ====================

    /**
     * LLMConfig 是否真的建出了 {@code {name}ChatModel} Bean。
     *
     * <p>那些 Bean 是用 {@code registerSingleton} 手动注册的，{@code containsBean} 同样能命中。</p>
     */
    private boolean beanRegistered(String name) {
        return name != null && !name.isBlank() && applicationContext.containsBean(name + "ChatModel");
    }

    /** 该条目是否真的能被调用（包级可见便于单测） */
    static boolean usable(ModelConfigProperties.ModelConfig mc,
                          Set<String> installedOllamaModels,
                          String globalDashScopeKey,
                          String globalOpenAiKey) {
        String type = mc.getType() == null ? "" : mc.getType().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "ollama" -> installedOllamaModels.contains(normalizeOllamaName(mc.getModel()));
            case "dashscope" -> keyConfigured(globalDashScopeKey);
            case "openai" -> keyConfigured(orBlank(mc.getApiKey()) ? globalOpenAiKey : mc.getApiKey());
            default -> false;
        };
    }

    /**
     * key 是否是真配的。
     *
     * <p>空白与含 {@code $}（占位符没解析出来）与 LLMConfig 的判据一致；
     * 额外挡掉两类「看着配了其实调不通」：{@code sk-your...} 模板值（不含 {@code $}，能骗过
     * LLMConfig），以及短得不像真 key 的值（见 {@link #MIN_CLOUD_KEY_LENGTH}）。</p>
     */
    static boolean keyConfigured(String key) {
        if (key == null || key.isBlank() || key.contains("$")) {
            return false;
        }
        String k = key.trim();
        if (k.toLowerCase(Locale.ROOT).startsWith(PLACEHOLDER_KEY_PREFIX)) {
            return false;
        }
        return k.length() >= MIN_CLOUD_KEY_LENGTH;
    }

    /**
     * 归一化 ollama 模型名用于比对。
     *
     * <p>ollama 的 {@code /api/tags} 给的是带标签的 {@code qwen35-9b:latest}，
     * 而配置里通常写 {@code qwen35-9b}——不补 {@code :latest} 会误判成「未安装」。</p>
     */
    static String normalizeOllamaName(String name) {
        if (name == null) {
            return "";
        }
        String n = name.trim().toLowerCase(Locale.ROOT);
        return n.isEmpty() || n.contains(":") ? n : n + ":latest";
    }

    private static boolean orBlank(String s) {
        return s == null || s.isBlank();
    }

    /** 默认项若被过滤掉了（比如 sqlchat.model 指向未安装的模型），退到第一个可用项 */
    private String pickDefault(List<SqlChatModelCatalogVO.ModelItem> items) {
        String configuredDefault = nl2SqlService.defaultModelName();
        boolean present = items.stream().anyMatch(i -> i.getName().equals(configuredDefault));
        if (present) {
            return configuredDefault;
        }
        if (!items.isEmpty()) {
            log.warn("ChatSQL 默认模型 '{}' 不可用，已退到 '{}'", configuredDefault, items.get(0).getName());
            return items.get(0).getName();
        }
        return configuredDefault;
    }

    // ==================== ollama 已安装列表 ====================

    /**
     * 读 ollama {@code /api/tags} 的已安装模型名（归一化后）。
     *
     * <p>探活失败返回空集合：此时 ollama 模型一个都跑不了，按「不展示不可用」的原则应当全部隐藏；
     * 前端下拉会显示「暂无可用模型」，比列出一堆选了就报错的条目更诚实。</p>
     */
    private Set<String> installedOllamaModels() {
        if (ollamaBaseUrl.isBlank()) {
            return Set.of();
        }
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(TAGS_TIMEOUT).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(ollamaBaseUrl.replaceAll("/+$", "") + "/api/tags"))
                    .timeout(TAGS_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("ChatSQL 读取 ollama 模型列表失败: HTTP {}", resp.statusCode());
                return Set.of();
            }
            JsonNode root = json.readTree(resp.body());
            Set<String> names = new HashSet<>();
            for (JsonNode m : root.path("models")) {
                String name = m.path("name").asText("");
                if (!name.isBlank()) {
                    names.add(normalizeOllamaName(name));
                }
            }
            return names;
        } catch (Exception e) {
            log.warn("ChatSQL 读取 ollama 模型列表异常（将隐藏全部 ollama 模型）: {}", e.getMessage());
            return new LinkedHashSet<>();
        }
    }
}
