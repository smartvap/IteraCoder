# 逆向问答 Agent 设计说明

包路径：`com.agenthub.ai.reverse.agent`（服务）+ `com.agenthub.ai.reverse.dto`（结果 DTO）
作者：niezhuangzhuang　更新时间：2026-11-24

## 1. 对外签名（api 成员按此调用）

```java
@Service
public class ReverseAgentService {
    public ReverseChatResult ask(Long jobId, String question);
}

// com.agenthub.ai.reverse.dto.ReverseChatResult
//   String content;                    模型中文回答（异常时为友好错误文案）
//   List<ReverseToolCall> toolCalls;   本轮实际发生的工具调用记录（既有 entity）
//   boolean insufficientEvidence;      true = 本轮无任何工具调用，回答缺证据
```

`ask` 不抛异常：参数缺失、模型未配置、模型调用失败均返回友好中文文案 + `insufficientEvidence=true`。

## 2. 工具清单（ReverseAgentTools，7 个 @Tool，全部只读 + 审计）

| 工具名 | 参数 | 数据来源（既有 mapper） | 用途 |
|---|---|---|---|
| reverse_job_stats | jobId | ReverseJobMapper.selectById | 作业统计：包/单元/类/方法/边数、状态 |
| reverse_module_list | jobId | ReverseClassMapper.selectMaps(DISTINCT module) | 部署包/模块清单 |
| reverse_top_referenced | jobId, module?, topN | ReverseClassEdgeMapper.topReferenced | 被依赖最多类 Top-N（核心类） |
| reverse_class_dependencies | jobId, fqn, topN | ReverseClassEdgeMapper.topOut | 该类依赖了谁 |
| reverse_class_callers | jobId, fqn, topN | ReverseClassEdgeMapper.topIn | 谁依赖该类 |
| reverse_class_detail | jobId, fqn | ReverseClassMapper.selectOne(job_id+fqn) | 类详情（文件路径/行号/方法数等） |
| reverse_class_search | jobId, kw, limit | ReverseClassMapper.search | 类名模糊检索（定位准确 fqn 的入口） |

约定：
- `topN/limit` 缺省 10/20，上限 50，防止结果撑爆上下文；
- fqn 为斜杠分隔格式（`com/huawei/crm3ms/order/service/OrderService`），工具描述与 system prompt 都引导模型先 search 再查依赖/详情；
- **每次工具调用**（含空结果）写一条 `tb_reverse_tool_call`：toolName / argsJson / resultRows / elapsedMs / jobId，复用 ReverseToolCallMapper；审计写库失败仅告警不阻断工具结果，但本轮收集器仍登记，保证 insufficientEvidence 判定准确。

## 3. 防编造机制

1. **system prompt 硬性约束**：必须先调工具再回答；类名/包名/数值必须来自工具结果；查无数据必须明说「未查询到数据」；回答附引用工具名与关键数值；
2. **工具空结果返回明确文案**（不是空串），如「未查询到 xxx（fqn 可能不正确，请先用 reverse_class_search 确认）」，杜绝模型把空结果脑补成数据；
3. **insufficientEvidence 兜底**：本轮一次工具都没调用时置 true，前端据此提示「回答未基于查询结果」；
4. **模型输出为空**（思考链耗尽 num_predict 的已知症状，见 application-local.yml 注释）时返回提示文案，不返回半截内容。

## 4. 模型配置（复用 sqlchat/rcagent 既有接入模式）

- 模型 Bean 由 server `LLMConfig` 按 `spring.ai.models[]` 注册为 `{name}ChatModel`；本服务注入 `Map<String, ChatModel>`，按 `spring.ai.primary`（local 为 **qwen35-9b**）解析，缺失时回退第一个注册模型——与 `SqlChatNl2SqlService` 的 resolveModel 一致；
- Ollama 判断沿用 sqlchat 的 `getDefaultOptions() instanceof OllamaChatOptions`（外层有 LoggingChatModel 包装，不能看类名）；
- **温度**：不在代码覆盖（yml 已设字段优先级高于运行期 options，代码覆盖实测无效），沿用 local 配置 qwen35-9b 的 0.7；
- **num_predict**：代码兜底放大到 **2048**（OllamaChatOptions.numPredict），因 qwen35-9b 为思考型模型，思考链计入该配额；local 配置 max-tokens=2048 与之一致；
- **思考链不关闭**：问答场景保留推理（sqlchat 的 disableThinking 是 NL→SQL 场景专属做法）；
- num-ctx 沿用 local 配置 16384；
- ChatClient 在构造器一次性构建（线程安全），每轮通过 `.tools(reverseAgentTools)` 注册工具。

## 5. 工具调用捕获方式

Spring AI 默认 ToolCallingManager 在调用线程内同步执行 @Tool 方法，故 `ReverseAgentTools` 用 ThreadLocal 收集器：`ask()` 先 `beginRound()` 绑定列表，工具方法执行时写入审计表并登记进列表，`ask()` 结束（finally `endRound()` 解绑）后读取列表填充 `ReverseChatResult.toolCalls` 并判定 `insufficientEvidence`。

## 6. 已知边界（运行期风险，编译已验证）

- 逆向模块为纯库（无 @SpringBootApplication），模型 Bean 与 Mapper 扫描均依赖 server 装配（包名未变 + server 依赖本模块，见模块化交接说明）；启动级行为未验证；
- 工具调用依赖 OllamaChatModel 内部默认 ToolCallingManager 对 @Tool 的支持，若升级 Spring AI 需回归验证；
- 工具方法参数由模型生成（JSON→Long/String/Integer 自动转换），异常入参由空值归一化兜底（clamp/isBlank）。
