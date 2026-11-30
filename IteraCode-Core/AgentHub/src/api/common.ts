/**
 * 后端 API 常量枚举
 */

export const enum AgentApi {
  Decompose = "/agent/decompose",
  Confirm = "/agent/confirm",
  Result = "/agent/result",
}

export const enum AuthApi {
  Login = "/user/login",
  Register = "/user/register",
  Password = "/user/updatePassword",
  UserInfo = "/user/{id}",
}

export const enum ChatApi {
  Stream = "/chat/stream",
  Send = "/chat/send",
  Models = "/chat/models",
  SimpleChat = "/chat/simple",
  StreamChat = "/chat/stream",
}

export const enum RagApi {
  StreamRag = "/ai/rag",
}

export const enum AdminApi {
  Models = "/admin/models",
}

export const enum OneApi {
  AddOneApi = "/one-api",
  QueryApi = "/select",
  ChangeApi = "/change/",
  QueryOneApi = "/select/",
  DeleteOneApi = "/delete/",
  DeleteApi = "/delete",
}

export const enum DrawApi {
  DrawApi = "/draw/",
}

export const enum LogInfoApi {
  QueryPage = "/log/page",
  BatchDelete = "/log/batch",
}

export const enum UserApi {
  QueryPage = "/user/page",
  Download = "/user/download",
  Register = "/user/register",
  Update = "/user/update",
  Login = "/user/login",
  UpdatePassword = "/user/updatePassword",
}

export const enum WorkflowApi {
  Route  = "/chat2/route",
  Start  = "/workflow/start",
  State  = "/workflow/state",
  Resume = "/workflow/resume",
  Recover = "/workflow/recover",
}

export const enum ProjectApi {
  Save   = "/project/save",
  Deploy = "/project/deploy",
  DockerCheck = "/project/docker-check",
}

/**
 * ChatSQL（自然语言问答生成 SQL）接口路径
 * 说明：后端实现尚未落地，前端按此契约先行开发
 */
export const enum SqlChatApi {
  /** 数据源管理（列表 / 新增 / 修改 / 删除 / 连通性测试） */
  Datasources = "/sqlchat/datasources",
  /** 自然语言生成 SQL 的 SSE 流 */
  Stream = "/sqlchat/stream",
  /** 执行生成的 SQL 并取回结果集 */
  Execute = "/sqlchat/execute",
  /** 按会话列出历史问答任务（含事件数组，用于重建对话） */
  Tasks = "/sqlchat/tasks",
  /** 单个问答任务：删除（重新生成）/ 重命名空间由调用方拼接 */
  Task = "/sqlchat/task",
  /** 可用对话模型目录（Bean 名，可直接回传给 /stream?model=） */
  Models = "/sqlchat/models",
}

/** 多数据源注册表（治理层 /api/v1/datasource/**，15 个端点） */
export const enum DatasourceApi {
  Register = "/datasource/register",
  Update = "/datasource/{dsId}/update",
  Delete = "/datasource/{dsId}/delete",
  Enable = "/datasource/{dsId}/enable",
  Disable = "/datasource/{dsId}/disable",
  Detail = "/datasource/{dsId}",
  Page = "/datasource/page",
  TestConnection = "/datasource/test-connection",
  HealthCheck = "/datasource/{dsId}/health-check",
  HealthLogs = "/datasource/{dsId}/health-logs",
  AuditLogs = "/datasource/{dsId}/audit-logs",
  SpaceBind = "/datasource/{dsId}/space/bind",
  SpaceOptions = "/datasource/space/options",
  DbTypes = "/datasource/db-types",
  OpsSummary = "/datasource/{dsId}/ops-summary",
}

/** llm-wiki 知识库（知识层 /api/v1/llmwiki/**，13 个端点） */
export const enum LlmWikiApi {
  Health = "/llmwiki/health",
  Spaces = "/llmwiki/spaces",
  Space = "/llmwiki/spaces/{name}",
  Pages = "/llmwiki/spaces/{space}/pages",
  Sync = "/llmwiki/spaces/{space}/pages/sync",
  Upload = "/llmwiki/spaces/{space}/pages/upload",
  Search = "/llmwiki/spaces/{space}/search",
  Task = "/llmwiki/tasks/{taskId}",
}
