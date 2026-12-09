/**
 * ChatSQL（自然语言问答 → SQL）接口封装
 *
 * 约定：
 * 1. 后端实现尚未落地，本文件按《2026-09-18-sqlchat-design.md》契约先行定义；
 * 2. service 的响应拦截器已解包，故方法直接返回业务类型（与 api/ChatApi.ts 一致）；
 * 3. 数据源密码只写不读——请求体可带 password，响应体不返回该字段。
 */

import service from "@/http"
import { SqlChatApi } from "./common"

/** 支持的数据源类型（保持数组形态，便于下拉框遍历） */
export const DATASOURCE_TYPES = [
  "MYSQL",
  "OCEANBASE",
  "ORACLE",
  "POSTGRESQL",
  "SQLSERVER",
  "DM",
  "KINGBASE",
] as const

export type DataSourceType = (typeof DATASOURCE_TYPES)[number]

/** 数据源（响应体，不含密码） */
export interface DataSource {
  id: number
  name: string
  type: DataSourceType
  host: string
  port: number
  databaseName: string
  schemaName?: string
  username: string
  extraParams?: string
  enabled: boolean
  createdAt?: string
}

/** 数据源新增 / 修改请求体 */
export interface DataSourcePayload {
  name: string
  type: DataSourceType
  host: string
  port: number
  databaseName: string
  schemaName?: string
  username: string
  /** 仅写入，不回显 */
  password?: string
  extraParams?: string
  enabled?: boolean
}

/** 连通性测试结果 */
export interface DatasourceTestResult {
  ok: boolean
  message: string
  latencyMs: number
}

/** 表字段元信息 */
export interface SchemaColumn {
  name: string
  type: string
  nullable: boolean
  comment?: string
  isPrimaryKey?: boolean
}

/** 表元信息 */
export interface SchemaTable {
  name: string
  /** 所属库（多库注入时用于渲染 `库.表`） */
  database?: string
  /** 是否已有数据；false 多为只有表结构的空壳库 */
  hasData?: boolean
  comment?: string
  columns: SchemaColumn[]
}

/** 某个数据源的完整表结构 */
export interface DatabaseSchema {
  databaseName: string
  /** 本次读取覆盖的库 */
  databases?: string[]
  tables: SchemaTable[]
}

/** 数据源下的库（含表数与是否有数据） */
export interface DatabaseInfo {
  name: string
  tableCount: number
  withDataCount: number
  hasData: boolean
}

/** SQL 执行结果集 */
export interface ExecuteResult {
  columns: string[]
  rows: unknown[][]
  rowCount: number
  elapsedMs: number
  /** 是否因 maxRows 被截断 */
  truncated: boolean
}

/** 证据来源：auto = 结构化注入，manual = 人工维护，wiki = llm-wiki 知识页命中 */
export type EvidenceSource = "auto" | "manual" | "wiki"

/** 知识库命中证据 */
export interface SqlChatEvidence {
  kind: "table" | "column" | "template" | "relation" | "wiki"
  /** 结构化证据为「库.表」；wiki 证据为知识页 title，title 为空时才回退成 page path */
  name: string
  detail?: string
  source: EvidenceSource
}

/** 工作流环节标识 */
export type SqlChatStepKey = "intent" | "retrieve" | "generate" | "validate"

/** 置信度档位 */
export type ConfidenceLevel = "high" | "medium" | "low"

/** SSE 事件（data 行为单行 JSON） */
export type SqlChatEvent =
  | { type: "step"; step: SqlChatStepKey; status: "start" | "done"; content?: string }
  | { type: "sql"; delta: string }
  | { type: "evidence"; items: SqlChatEvidence[] }
  | { type: "confidence"; value: number; level: ConfidenceLevel; reason?: string }
  | { type: "warning"; message: string }
  | { type: "error"; message: string }
  | { type: "done"; sqlId?: string }

/** SSE 建连参数 */
export interface SqlChatStreamParams {
  /** 任务 id：前端生成并持久化，同一个 id 再建连 = 续接而非重新生成 */
  taskId: string
  datasourceId: number
  question: string
  sessionId: string
  model?: string
  autoExecute?: boolean
  /** 注入的知识库表范围（`库.表` 或裸表名），空数组 = 全库注入 */
  tables?: string[]
  /** 注入的库，空数组 = 数据源下全部库 */
  databases?: string[]
}

/** 一轮问答任务（服务端落库形态） */export interface SqlChatTask {
  taskId: string
  sessionId?: string
  datasourceId?: number
  question: string
  tables?: string
  model?: string
  status: "running" | "done" | "error"
  /** SSE 事件数组，用与实时流完全相同的逻辑重放即可还原卡片 */
  events: SqlChatEvent[]
  createTime?: string
}

/** 可选的对话模型（来自 spring.ai.models，天然不含 embedding 模型） */
export interface SqlChatModelInfo {
  /** Bean 名，直接作为 /sqlchat/stream?model= 的值 */
  name: string
  /** 底层模型名 */
  model: string
  /** ollama / dashscope / openai */
  type: string
  /** 温度 */
  temperature: number
}

/** 模型目录 */
export interface SqlChatModelCatalog {
  /** 未显式选择时真实生效的模型 Bean 名 */
  defaultModel: string
  models: SqlChatModelInfo[]
}

/**
 * 统一解包统一响应体 {@code {code,message,data}}。
 *
 * <p>必须做这层：后端全局异常处理器对业务异常也返回 <b>HTTP 200</b>，只是把错误码放在 body 的
 * {@code code} 字段（如只读校验失败 = 40300）。service 的响应拦截器只取 res.data，不会因为
 * code!=0 而 reject，所以不判 code 就会把错误体当成业务数据返回给调用方。</p>
 */
async function unwrap<T>(p: Promise<any>): Promise<T> {
  const res = await p
  if (res && typeof res === "object" && "code" in res) {
    if (res.code !== 0) {
      throw new Error(res.message || `请求失败（code=${res.code}）`)
    }
    return res.data as T
  }
  return res as T
}

/** 查询数据源列表 */
export function listDatasources(): Promise<DataSource[]> {
  return unwrap<DataSource[]>(service.get(SqlChatApi.Datasources))
}

/** 新增数据源 */
export function createDatasource(payload: DataSourcePayload): Promise<DataSource> {
  return unwrap<DataSource>(service.post(SqlChatApi.Datasources, payload))
}

/** 修改数据源 */
export function updateDatasource(id: number, payload: DataSourcePayload): Promise<DataSource> {
  return unwrap<DataSource>(service.put(`${SqlChatApi.Datasources}/${id}`, payload))
}

/** 删除数据源 */
export function deleteDatasource(id: number): Promise<void> {
  return unwrap<void>(service.delete(`${SqlChatApi.Datasources}/${id}`))
}

/** 测试数据源连通性 */
export function testDatasource(id: number): Promise<DatasourceTestResult> {
  return unwrap<DatasourceTestResult>(service.post(`${SqlChatApi.Datasources}/${id}/test`))
}

/** 列出数据源下的库（用于「数据库」多选：>1 个才显示，空库灰显且默认不勾） */
export function listDatabases(id: number): Promise<DatabaseInfo[]> {
  return unwrap<DatabaseInfo[]>(service.get(`${SqlChatApi.Datasources}/${id}/databases`))
}

/** 拉取表结构（可指定库；不传 = 数据源下全部库） */
export function getDatasourceSchema(id: number, databases?: string[]): Promise<DatabaseSchema> {
  const qs = databases && databases.length > 0 ? `?databases=${encodeURIComponent(databases.join(","))}` : ""
  return unwrap<DatabaseSchema>(service.get(`${SqlChatApi.Datasources}/${id}/schema${qs}`))
}

/** 执行 SQL 并取回结果集（后端仅允许只读语句） */
export function executeSql(payload: {
  datasourceId: number
  sql: string
  maxRows?: number
}): Promise<ExecuteResult> {
  return unwrap<ExecuteResult>(service.post(SqlChatApi.Execute, { maxRows: 500, ...payload }))
}

/** 拉取可用对话模型目录（Bean 名形态，选了什么就真的用什么） */
export function listChatModels(): Promise<SqlChatModelCatalog> {
  return unwrap<SqlChatModelCatalog>(service.get(SqlChatApi.Models))
}

/** 按会话拉取历史问答任务（服务端落库，刷新后据此重建对话） */
export function listTasks(sessionId: string): Promise<SqlChatTask[]> {
  return unwrap<SqlChatTask[]>(service.get(SqlChatApi.Tasks, { params: { sessionId } }))
}

/** 删除任务（「重新生成」先删再建，避免旧事件被重放） */
export function deleteTask(taskId: string): Promise<boolean> {
  return unwrap<boolean>(service.delete(`${SqlChatApi.Task}/${encodeURIComponent(taskId)}`))
}

/** 停止一次生成（任务已与连接解耦，断开不再等于停止） */
export function cancelTask(taskId: string): Promise<boolean> {
  return unwrap<boolean>(service.post(`${SqlChatApi.Task}/${encodeURIComponent(taskId)}/cancel`))
}

/**
 * 拼接 SSE 建连地址
 * 使用 EventSource 无法自定义请求头，鉴权依赖 Cookie / 网关放行
 */
export function buildStreamUrl(params: SqlChatStreamParams): string {
  const qs = new URLSearchParams()
  qs.set("taskId", params.taskId)
  qs.set("datasourceId", String(params.datasourceId))
  qs.set("question", params.question)
  qs.set("sessionId", params.sessionId)
  if (params.model) qs.set("model", params.model)
  if (params.autoExecute) qs.set("autoExecute", "true")
  if (params.tables && params.tables.length > 0) qs.set("tables", params.tables.join(","))
  if (params.databases && params.databases.length > 0) qs.set("databases", params.databases.join(","))
  return `${service.defaults.baseURL}${SqlChatApi.Stream}?${qs.toString()}`
}
