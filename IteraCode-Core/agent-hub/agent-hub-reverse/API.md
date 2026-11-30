# agent-hub-reverse API 接口清单（B-06）

前缀：`/api/v1/reverse`，控制器：`com.agenthub.ai.reverse.controller.ReverseJobController`。

统一响应体：`com.agenthub.ai.reverse.common.ApiResponse<T>`，字段 `code`（int，0 成功）/ `data` / `msg`，与 agent-hub-server 的 BaseResponse 结构一致，前端 unwrap 取 `data`。业务校验失败返回 `code=500` + `msg` 原因。

例外：`/artifacts/{id}/download` 与 `/artifacts/preview/{token}` 为文件流接口，直接返回二进制流（`Content-Disposition: attachment`），不走 ApiResponse。

| # | 方法 | 路径 | 参数 | 响应 |
|---|------|------|------|------|
| 1 | GET | `/jobs` | query：`name`（模糊）、`status`（精确）、`pageNum`（默认 1）、`pageSize`（默认 10） | `ApiResponse<Page<ReverseJob>>`，按 created_at 降序 |
| 2 | GET | `/jobs/{id}` | path：作业 ID | `ApiResponse<ReverseJob>` |
| 3 | POST | `/jobs` | body：`{name, sourceType, sourcePath, authorized, options}`；校验 `authorized=true` 且 `sourcePath` 在配置 `agenthub.reverse.allowedSourceRoots` 白名单内 | `ApiResponse<ReverseJob>`，入库 `status=QUEUED`、`progress=0`，作业号 `RV+yyyyMMddHHmmss+3位序号`；流水线 Runner（B-04）接入后由状态机调度执行，当前仅入库排队 |
| 4 | POST | `/jobs/{id}/cancel` | path：作业 ID | `ApiResponse<Void>`；仅 `RUNNING/QUEUED` 可取消，置 `CANCELED` |
| 5 | POST | `/jobs/{id}/rerun` | path：作业 ID | `ApiResponse<Void>`；置回 `QUEUED`、`progress=0`、清 `errorMsg` |
| 6 | GET | `/jobs/{id}/receipts` | path：作业 ID | `ApiResponse<List<ReverseReceipt>>`，按 stage 执行顺序（tb_reverse_receipt） |
| 7 | GET | `/jobs/{id}/artifacts` | path：作业 ID | `ApiResponse<List<ReverseArtifact>>`；previewable 由 kind 是否为 HTML_* 判断（HTML_ARCHIFY/HTML_TREE/HTML_STANDALONE，另含 PREVIEW_PNG，见 `ArtifactKind.isPreviewable`） |
| 8 | GET | `/jobs/{id}/logs` | query：`tail`（默认 20） | `ApiResponse<JobLogResponse{errorMsg, lines}>`；当前阶段无日志文件（B-04 接入后读作业工作目录），现阶段返回 `job.errorMsg` 与空列表 |
| 9 | GET | `/jobs/{id}/classes` | query：`kw`（name/fqn 模糊）、`limit`（默认 50，上限 500） | `ApiResponse<List<ReverseClassInfo>>`（tb_reverse_class） |
| 10 | GET | `/jobs/{id}/tool-calls` | path：作业 ID | `ApiResponse<List<ReverseToolCall>>`，按 created_at 降序（tb_reverse_tool_call） |
| 11 | GET | `/artifacts/{id}/download` | path：产物 ID | 文件流（`storage=LOCAL` 读 path）；OSS 存储返回 501；产物/文件不存在返回 404 |
| 12 | POST | `/artifacts/{id}/preview-token` | path：产物 ID | `ApiResponse<{token}>`；UUID 存内存 ConcurrentHashMap，5 分钟过期（定时清理） |
| 13 | GET | `/artifacts/preview/{token}` | path：预览 token | 校验通过后同 #11 文件流；token 无效/过期返回 404 |
| 14 | POST | `/chat` | body：`{jobId, question}` | `ApiResponse<ReverseChatResult{content, toolCalls, insufficientEvidence}>`；按约定签名调用 `ReverseAgentService.ask(Long, String)` |

数据访问复用 B-01/B-02 既有 entity/mapper（ReverseJobMapper、ReverseReceiptMapper.listByJob、ReverseArtifactMapper.listByJob、ReverseClassMapper.search、ReverseToolCallMapper），业务逻辑集中在 `service/ReverseJobService`。
