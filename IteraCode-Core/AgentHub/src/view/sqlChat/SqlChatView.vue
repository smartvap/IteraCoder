<template>
  <div class="agent-chat">
    <!-- ===== 会话顶栏 ===== -->
    <div class="session-topbar">
      <div class="topbar-scroll">
        <div
          v-for="s in sessions"
          :key="s.id"
          class="topbar-item"
          :class="{ active: s.id === currentSessionId }"
          @click="handleSwitchSession(s.id)"
        >
          <span class="topbar-item-title">{{ s.title }}</span>
          <button class="topbar-item-del" title="删除对话" @click.stop="handleDeleteSession(s.id)">
            <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </div>
        <el-tooltip content="新建对话" placement="bottom">
          <button class="topbar-new" @click="handleNewSession">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 5v14M5 12h14" />
            </svg>
          </button>
        </el-tooltip>
      </div>
    </div>

    <!-- ===== 工具栏 ===== -->
    <div class="agent-chat-toolbar">
      <div class="toolbar-left">
        <el-select
          v-model="datasourceId"
          placeholder="选择数据源"
          size="small"
          style="width: 190px"
          :loading="loadingDs"
          clearable
          :no-data-text="datasources.length === 0 ? '暂无启用中的数据源' : '无匹配项'"
          @change="onDatasourceChange"
        >
          <el-option v-for="d in datasources" :key="d.id" :label="d.name" :value="d.id" />
        </el-select>
        <el-select
          v-if="hasDatabaseChoice"
          v-model="selectedDatabases"
          multiple
          collapse-tags
          collapse-tags-tooltip
          size="small"
          style="width: 220px"
          placeholder="数据库（默认仅有数据的库）"
          @change="onDatabasesChange"
        >
          <el-option
            v-for="db in databases"
            :key="db.name"
            :label="
              db.hasData
                ? `${db.name}（${db.withDataCount}/${db.tableCount} 张有数据）`
                : `${db.name}（无数据）`
            "
            :value="db.name"
          />
        </el-select>
        <el-tooltip content="数据源与智能体配置（治理层注册表）" placement="bottom">
          <el-button text size="small" @click="gotoDatasourceConfig">
            <el-icon><Setting /></el-icon>
          </el-button>
        </el-tooltip>

        <el-select
          v-model="selectedModel"
          placeholder="选择模型"
          size="small"
          style="width: 200px; margin-left: 6px"
          :loading="loadingModels"
          :no-data-text="modelLoadError || '暂无可用模型'"
        >
          <el-option
            v-for="m in availableModels"
            :key="m.name"
            :label="m.name === m.model ? m.name : `${m.name}（${m.model}）`"
            :value="m.name"
          >
            <span class="model-opt">
              <span>{{ m.name }}</span>
              <span class="model-opt-hint">{{ m.model }} · temp {{ m.temperature }}</span>
            </span>
          </el-option>
        </el-select>
        <el-tooltip content="刷新模型列表" placement="bottom">
          <el-button text size="small" @click="fetchModels" :loading="loadingModels">
            <el-icon><Refresh /></el-icon>
          </el-button>
        </el-tooltip>

        <el-tooltip content="关闭后生成 SQL 需人工确认再执行" placement="bottom">
          <el-switch
            v-model="autoExecute"
            size="small"
            inline-prompt
            active-text="自动执行"
            inactive-text="人工确认"
            style="margin-left: 8px"
          />
        </el-tooltip>
      </div>
      <div class="toolbar-right">
        <span class="token-usage" title="今日Token用量">今日 {{ todayTokens.toLocaleString() }} tokens</span>
        <el-tooltip content="表结构（知识库范围）" placement="bottom">
          <el-button text size="small" :disabled="!datasourceId" @click="openSchema">
            <el-icon><Grid /></el-icon>
          </el-button>
        </el-tooltip>
        <el-tooltip content="清空当前对话" placement="bottom">
          <el-button text size="small" :disabled="messages.length === 0" @click="clearChat">
            <el-icon><Delete /></el-icon>
          </el-button>
        </el-tooltip>
      </div>
    </div>

    <!-- ===== 消息区 ===== -->
    <div class="session-turn">
      <div ref="sessionContentRef" class="session-content" @scroll="handleScroll">
        <div v-if="messages.length === 0 && !isStreaming" class="empty-state">
          <div class="empty-icon">
            <svg width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="#8f8f8f" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">
              <ellipse cx="12" cy="5" rx="8" ry="3" />
              <path d="M4 5v14c0 1.66 3.58 3 8 3s8-1.34 8-3V5" />
              <path d="M4 12c0 1.66 3.58 3 8 3s8-1.34 8-3" />
            </svg>
          </div>
          <p class="empty-title">用自然语言查询数据</p>
          <p class="empty-desc">
            {{ datasourceId ? "例如：查询上个月销售额最高的 10 个商品" : "请先在左上角选择数据源" }}
          </p>
        </div>

        <template v-for="(msg, i) in messages" :key="msg.id">
          <!-- 用户消息 -->
          <div v-if="msg.role === 'user'" class="msg-user">
            <div class="msg-user-text">{{ msg.content }}</div>
          </div>

          <!-- 助手：SQL 工作流卡片 -->
          <div v-else class="msg-assistant">
            <div class="workflow-card">
              <div class="wf-header">
                <span class="wf-title">SQL 生成</span>
                <span class="wf-status" :class="'wf-status-' + cardStatus(msg)">{{ cardStatusText(msg) }}</span>
              </div>

              <!-- 环节进度 -->
              <div v-if="msg.sql" class="wf-progress">
                <div v-for="st in msg.sql.steps" :key="st.key" class="wf-step-row">
                  <div class="wf-step" :class="{ done: st.status === 'done', active: st.status === 'active' }">
                    <span class="wf-step-icon">{{ st.status === "done" ? "\u2713" : st.status === "active" ? "\u22EF" : "\u25CB" }}</span>
                    <span class="wf-step-name">{{ st.name }}</span>
                    <span v-if="st.content" class="wf-step-toggle" @click="st.show = !st.show">
                      {{ st.show ? "收起" : "展开" }}
                    </span>
                  </div>
                  <div v-if="st.status === 'active' && !st.content" class="wf-step-body">
                    <span class="wf-thinking">处理中<span class="thinking-dot">.</span><span class="thinking-dot">.</span><span class="thinking-dot">.</span></span>
                  </div>
                  <div v-if="st.content && !st.show" class="wf-step-body wf-step-preview" @click="st.show = true">
                    <span class="wf-step-expand-hint">{{ st.content.slice(0, 160) }}<template v-if="st.content.length > 160">...（点击展开）</template></span>
                  </div>
                  <div v-if="st.content && st.show" class="wf-step-body wf-step-text">
                    <span class="wf-step-collapse-btn" @click="st.show = false">▴ 收起</span>{{ st.content }}
                  </div>
                </div>
              </div>

              <!-- SQL 代码块 -->
              <div v-if="msg.sql && msg.sql.sql" class="sql-block">
                <div class="sql-block-head">
                  <span class="sql-lang">SQL</span>
                  <span
                    v-if="msg.sql.confidence"
                    class="sql-badge"
                    :class="'sql-badge-' + msg.sql.confidence.level"
                    :title="msg.sql.confidence.reason || ''"
                  >
                    置信度 {{ Math.round(msg.sql.confidence.value * 100) }}% · {{ CONFIDENCE_TEXT[msg.sql.confidence.level] }}
                  </span>
                  <span class="sql-block-ops">
                    <el-button
                      text
                      size="small"
                      :disabled="!datasourceId || isStreaming"
                      @click="regenerate(i)"
                    >
                      重新生成
                    </el-button>
                    <el-button text size="small" @click="copySql(msg.sql)">复制</el-button>
                    <el-button text size="small" :disabled="!!msg.sql._bogus" @click="msg.sql._editing = !msg.sql._editing">
                      {{ msg.sql._editing ? "完成" : "编辑" }}
                    </el-button>
                    <el-button
                      text
                      size="small"
                      :disabled="!datasourceId || !!msg.sql._running || !!msg.sql._bogus"
                      :loading="!!msg.sql._running"
                      @click="runSql(i)"
                    >
                      执行
                    </el-button>
                  </span>
                </div>
                <textarea
                  v-if="msg.sql._editing"
                  v-model="msg.sql.sql"
                  class="sql-editor"
                  spellcheck="false"
                  rows="6"
                ></textarea>
                <pre v-else class="sql-code"><code>{{ msg.sql.sql }}</code></pre>
              </div>
              <div v-else-if="msg.status === 'streaming'" class="assistant-thinking">
                <span class="thinking-spinner"></span>正在生成 SQL
              </div>

              <!-- 置信度说明 -->
              <div v-if="msg.sql && msg.sql.confidence && msg.sql.confidence.reason" class="sql-reason">
                {{ msg.sql.confidence.reason }}
              </div>

              <!-- 知识库证据 -->
              <el-collapse v-if="msg.sql && msg.sql.evidence.length > 0" class="sql-evidence">
                <el-collapse-item :title="`知识库命中 ${msg.sql.evidence.length} 项`">
                  <div v-for="(ev, ei) in msg.sql.evidence" :key="ei" class="sql-evidence-row">
                    <span class="sql-evidence-kind">{{ EVIDENCE_KIND_TEXT[ev.kind] }}</span>
                    <span class="sql-evidence-name">{{ ev.name }}</span>
                    <span class="sql-evidence-src" :class="{ manual: ev.source === 'manual' }">
                      {{ EVIDENCE_SRC_TEXT[ev.source] }}
                    </span>
                    <el-button
                      v-if="ev.source === 'wiki'"
                      size="small"
                      text
                      type="primary"
                      @click="gotoKnowledgePage(ev.name)"
                    >查看知识页</el-button>
                    <span v-if="ev.detail" class="sql-evidence-detail">{{ ev.detail }}</span>
                  </div>
                </el-collapse-item>
              </el-collapse>

              <div v-if="msg.sql && msg.sql.warning" class="sql-warning">⚠ {{ msg.sql.warning }}</div>

              <div v-if="msg.sql && msg.sql.error" class="sql-error">
                <span>{{ msg.sql.error }}</span>
                <el-button text size="small" @click="regenerate(i)">重试</el-button>
              </div>

              <!-- 执行结果 -->
              <div v-if="msg.sql && msg.sql.result" class="sql-result">
                <div class="sql-result-head">
                  返回 {{ msg.sql.result.rowCount }} 行 · 耗时 {{ msg.sql.result.elapsedMs }}ms
                  <span v-if="msg.sql.result.truncated">（已截断，仅展示前 {{ msg.sql.result.rows.length }} 行）</span>
                </div>
                <el-table :data="resultRows(msg.sql.result)" border size="small" max-height="320" style="width: 100%">
                  <el-table-column
                    v-for="(col, ci) in msg.sql.result.columns"
                    :key="ci"
                    :prop="'c' + ci"
                    :label="col"
                    show-overflow-tooltip
                  />
                </el-table>
              </div>
            </div>
          </div>
        </template>
      </div>

      <button v-if="showJump" class="jump-to-bottom" @click="scrollToBottom(true)">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 5v14M5 12l7 7 7-7" />
        </svg>
      </button>
    </div>

    <!-- ===== 输入区 ===== -->
    <div class="prompt-region">
      <div class="prompt-container">
        <div class="prompt-editor" :class="{ focused: isFocused }">
          <textarea
            ref="textareaRef"
            v-model="inputText"
            class="prompt-textarea"
            rows="1"
            :placeholder="datasourceId ? '用自然语言描述你想查的数据…' : '请先选择数据源'"
            :disabled="isStreaming || !datasourceId"
            @focus="isFocused = true"
            @blur="isFocused = false"
            @keydown="handleKeydown"
            @input="autoResize"
          />
          <div class="prompt-actions">
            <span class="prompt-hint">{{ isStreaming ? "Esc 停止" : "Enter 发送 · Shift+Enter 换行" }}</span>
            <button v-if="isStreaming" class="send-btn stop" @click="stopStream">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="2" /></svg>
            </button>
            <button v-else class="send-btn" :class="{ primary: canSend }" :disabled="!canSend" @click="handleSend">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 19V5M5 12l7-7 7 7" />
              </svg>
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- ===== Schema 浏览抽屉 ===== -->
    <el-drawer v-model="schemaDrawer" title="表结构（知识库注入范围）" size="480px">
      <div v-if="!datasourceId" class="schema-empty">请先选择数据源</div>
      <template v-else>
        <div class="schema-header">
          <span>库：{{ (schema?.databases?.length ? schema.databases : [schema?.databaseName]).join("、") }} · 共 {{ schema?.tables.length || 0 }} 张表</span>
          <span class="schema-header-ops">
            <el-button text size="small" :loading="schemaLoading" @click="loadSchema">刷新</el-button>
            <el-button text size="small" :disabled="!schema" @click="checkAll(true)">全选</el-button>
            <el-button text size="small" :disabled="!schema" @click="checkAll(false)">清空</el-button>
          </span>
        </div>
        <div class="schema-hint">
          已选 {{ selectedTables.length }} 张表{{ selectedTables.length === 0 ? "（未选择 = 注入全库，表多时建议收敛范围）" : "" }}
        </div>
        <div v-if="schemaError" class="sql-error">{{ schemaError }}</div>
        <el-tree
          v-else-if="schema"
          ref="schemaTreeRef"
          class="schema-tree"
          :data="schemaTree"
          node-key="id"
          show-checkbox
          default-expand-all
          :props="{ label: 'label', children: 'children' }"
          @check="onSchemaCheck"
        />
        <el-skeleton v-else :rows="6" animated />
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
/**
 * ChatSQL —— 自然语言问答生成 SQL 的 Agent 对话页面
 *
 * <p>页面结构对齐 {@code view/chat/AgentChat.vue}，把「需求拆解工作流卡片」替换为
 * 「SQL 工作流卡片」（意图理解 → 知识库检索 → SQL 生成 → 校验 → 人工确认 → 执行取数）。</p>
 *
 * <p>本轮仅前端：后端 {@code /sqlchat/*} 尚未实现，接口不可用时页面降级为空态 / 错误态。</p>
 *
 * @module view/sqlChat/SqlChatView
 */
import { ref, reactive, computed, onMounted, onBeforeUnmount, nextTick, watch } from "vue"
import { ElMessage, ElMessageBox } from "element-plus"
import { Delete, Refresh, Setting, Grid } from "@element-plus/icons-vue"
import { useRoute, useRouter } from "vue-router"
import { getTodayTokenUsage } from "@/utils/dataRouter"
import {
  buildStreamUrl,
  cancelTask,
  deleteTask,
  executeSql,
  getDatasourceSchema,
  listChatModels,
  listDatabases,
  listDatasources,
  listTasks,
  type ConfidenceLevel,
  type DataSource,
  type DatabaseInfo,
  type DatabaseSchema,
  type EvidenceSource,
  type ExecuteResult,
  type SchemaTable,
  type SqlChatEvidence,
  type SqlChatEvent,
  type SqlChatModelInfo,
  type SqlChatStepKey,
  type SqlChatStreamParams,
  type SqlChatTask,
} from "@/api/SqlChatApi"

// ==================== 类型 ====================

/** 单个环节状态 */
interface WfStep {
  key: SqlChatStepKey
  name: string
  status: "pending" | "active" | "done"
  content?: string
  /** 展开态（UI 状态） */
  show: boolean
}

/** SQL 卡片状态 */
interface SqlCardState {
  steps: WfStep[]
  sql: string
  evidence: SqlChatEvidence[]
  confidence: { value: number; level: ConfidenceLevel; reason?: string } | null
  warning?: string
  error?: string
  status: "running" | "done" | "error"
  result: ExecuteResult | null
  _editing: boolean
  _running: boolean
  /** 输出退化：SQL 超长被丢弃，后端必然拒绝执行，前端直接禁用「执行」并引导重新生成 */
  _bogus?: boolean
}

/** 会话内消息 */
interface SqlMsg {
  id: number
  role: "user" | "assistant"
  content: string
  /** 助手消息对应的原始提问，用于重新生成 */
  question?: string
  /** 助手消息对应的服务端任务 id：这是「刷新后续接」的钥匙 */
  taskId?: string
  status: "thinking" | "streaming" | "done" | "error"
  sql?: SqlCardState
}

/**
 * 会话。
 *
 * <p>只存列表本身（标题 / 数据源 / 注入范围）；**消息不再落浏览器**——它们由后端按
 * {@code sessionId} 落库（{@code sqlchat_task} 表），打开时现取。这样刷新/重开页面
 * 既不会丢历史，正在跑的任务也能续接。</p>
 */
interface SqlSession {
  id: string
  title: string
  datasourceId: number | null
  tables: string[]
}

// ==================== 常量 ====================

const SESSIONS_KEY = "sqlchat_sessions"
const ACTIVE_KEY = "sqlchat_active_session"
/** 所选模型（Bean 名）——持久化，避免每次刷新都被重置成默认模型 */
const MODEL_KEY = "sqlchat_model"
/** 单个助手消息的最大 SSE 重连次数 */
const MAX_RETRY = 5
/** 单次查询最大返回行数 */
const MAX_ROWS = 500
/**
 * SQL 长度上限（字符），与后端 {@code SqlChatSqlValidator.MAX_SQL_CHARS} 对齐。
 *
 * <p>超过即视为模型输出退化（把同一片段无限重复）。历史任务里已经躺着这种记录，
 * 重放时要在前端也拦一次：否则卡片会渲染 73KB 垃圾、点「执行」只会拿到一个
 * 看不懂的只读校验失败。</p>
 */
const MAX_SQL_CHARS = 8000
/** 退化 SQL 在卡片上只展示这么长，避免刷出一整屏垃圾 */
const BOGUS_SQL_PREVIEW = 500

const STEP_DEFS: { key: SqlChatStepKey; name: string }[] = [
  { key: "intent", name: "意图理解" },
  { key: "retrieve", name: "知识库检索" },
  { key: "generate", name: "SQL 生成" },
  { key: "validate", name: "校验" },
]

const CONFIDENCE_TEXT: Record<ConfidenceLevel, string> = {
  high: "高",
  medium: "中",
  low: "低",
}

const EVIDENCE_KIND_TEXT: Record<SqlChatEvidence["kind"], string> = {
  table: "表",
  column: "字段",
  template: "SQL模板",
  relation: "表关系",
  wiki: "知识页",
}

const EVIDENCE_SRC_TEXT: Record<EvidenceSource, string> = {
  auto: "系统自动",
  manual: "人工维护",
  wiki: "知识库",
}

const STATUS_TEXT: Record<string, string> = {
  running: "生成中",
  done: "已完成",
  error: "已失败",
}

// ==================== 状态 ====================

const route = useRoute()
const router = useRouter()

const sessions = ref<SqlSession[]>([])
const currentSessionId = ref("")
const messages = reactive<SqlMsg[]>([])
const datasourceId = ref<number | null>(null)
const tables = ref<string[]>([])

const inputText = ref("")
const isStreaming = ref(false)
const isFocused = ref(false)
const autoExecute = ref(false)

const datasources = ref<DataSource[]>([])
const loadingDs = ref(false)
const selectedModel = ref("")
const availableModels = ref<SqlChatModelInfo[]>([])
/** 模型目录加载失败的原因（用于下拉的 no-data 文案，避免"空白的空列表"让人无从判断） */
const modelLoadError = ref("")
const loadingModels = ref(false)
const todayTokens = ref(0)

const schemaDrawer = ref(false)
const schema = ref<DatabaseSchema | null>(null)
const schemaLoading = ref(false)
const schemaError = ref("")
const schemaTreeRef = ref<any>(null)

const sessionContentRef = ref<HTMLDivElement>()
const textareaRef = ref<HTMLTextAreaElement>()

/** msgIndex -> 当前 SSE 连接 */
const streamConns = new Map<number, { es: EventSource | null; timer: number | null }>()

/** 自动滚动开关（用户上滑后暂停） */
const autoScroll = ref(true)
const showJump = computed(() => !autoScroll.value && messages.length > 0)
const canSend = computed(() => !!inputText.value.trim() && !isStreaming.value && !!datasourceId.value)

/** 可见会话对应的数据源/表范围（供流式参数使用） */
const selectedTables = computed(() => tables.value)

/** 当前数据源的库列表（>1 个才显示选择器） */
const databases = ref<DatabaseInfo[]>([])
/** 已选库；未选择过时默认取「有数据的库」（空壳库的表结构注入只会挤占预算） */
const selectedDatabases = ref<string[]>([])
const hasDatabaseChoice = computed(() => databases.value.length > 1)
const DATABASES_KEY = "sqlchat_databases"

// ==================== 会话与消息持久化 ====================

/** 消息自增 id（仅用于 v-for :key） */
let msgSeq = 0
function nextMsgId(): number {
  return ++msgSeq
}

/** 服务端任务 id：前端生成并落盘，刷新后带同一个 id 回来即续接 */
function newTaskId(): string {
  return "t_" + Date.now().toString(36) + "_" + Math.random().toString(36).slice(2, 8)
}

/** 从 localStorage 读取会话列表（只存列表，消息走服务端） */
function loadSessionsFromStorage() {
  let list: SqlSession[] = []
  try {
    list = JSON.parse(localStorage.getItem(SESSIONS_KEY) || "[]")
  } catch {
    list = []
  }
  // 兼容旧快照：里面可能带着 messages 字段，这里直接丢弃（消息已改由服务端提供）
  sessions.value = (Array.isArray(list) ? list : []).map((s) => ({
    id: s.id,
    title: s.title,
    datasourceId: s.datasourceId ?? null,
    tables: s.tables || [],
  }))
  const active = localStorage.getItem(ACTIVE_KEY) || ""
  const target = sessions.value.find((s) => s.id === active) || sessions.value[0]
  if (target) {
    currentSessionId.value = target.id
    // 必须把数据源一并恢复：卡片上的「执行」按钮由 datasourceId 驱动
    // （`:disabled="!datasourceId"`），只恢复消息不恢复数据源的话，刷新后历史 SQL
    // 全都变成「看得见点不动」。
    datasourceId.value = target.datasourceId ?? null
    tables.value = target.tables || []
  }
}

/** 写回 localStorage（列表 + 当前会话的数据源/注入范围） */
function saveSessions() {
  if (!currentSessionId.value) return
  const snapshot = sessions.value.map((s) =>
    s.id === currentSessionId.value ? { ...s, datasourceId: datasourceId.value, tables: tables.value } : s
  )
  sessions.value = snapshot
  localStorage.setItem(SESSIONS_KEY, JSON.stringify(snapshot))
  localStorage.setItem(ACTIVE_KEY, currentSessionId.value)
}

/**
 * 与后端 {@code SqlChatNl2SqlService.stripInvalidCatalogPrefix} 同规则：
 * {@code 库名.information_schema.} 是非法三段式（MySQL/OceanBase 会报 Catalog 不存在），
 * 去掉多余前缀。用于重放历史任务——库里存着修复前生成的那份，直接展示会让人点「执行」撞错。
 */
function stripInvalidCatalogPrefix(sql: string): string {
  return sql.replace(
    /(?<!['"\w])`?[A-Za-z_][A-Za-z0-9_$]*`?\s*\.\s*information_schema\s*\.\s*/gi,
    "information_schema."
  )
}

/** 由一条服务端任务还原出「用户提问 + 助手卡片」两条消息 */
function messagesFromTask(t: SqlChatTask): SqlMsg[] {
  const user: SqlMsg = { id: nextMsgId(), role: "user", content: t.question, status: "done" }
  const card = newCard()
  card.sql = ""
  ;(t.events || []).forEach((ev) => applyEvent(card, ev))
  card.sql = stripInvalidCatalogPrefix(card.sql)
  // 历史退化记录（生成于护栏上线之前）：不能当成 SQL 摆出来，否则用户点「执行」只会
  // 撞上后端的长文校验失败。这里就地截断 + 标明原因，把出路指向「重新生成」。
  if (card.sql.length > MAX_SQL_CHARS) {
    card.sql = card.sql.slice(0, BOGUS_SQL_PREVIEW) + "\n\n/* …（已截断：本次输出超长，疑似模型输出退化） */"
    card._bogus = true
    card._editing = false
    card.status = "error"
    card.error = `本次生成的 SQL 超长（${MAX_SQL_CHARS}+ 字符），已判定为模型输出退化并丢弃，不能执行。请点「重新生成」`
  }
  const assistant: SqlMsg = {
    id: nextMsgId(),
    role: "assistant",
    content: "",
    question: t.question,
    taskId: t.taskId,
    status: card._bogus ? "error" : t.status === "done" ? "done" : t.status === "error" ? "error" : "streaming",
    sql: card,
  }
  if (t.status === "done" && !card._bogus) {
    card.status = "done"
    card.steps.forEach((s) => {
      if (s.status === "active") s.status = "done"
    })
  } else if (t.status === "error" || card._bogus) {
    card.status = "error"
    card.steps.forEach((s) => {
      if (s.status === "active") s.status = "done"
    })
  }
  return [user, assistant]
}

/** 由任务还原流式建连参数（续接 / 重新生成用） */
function paramsFromTask(t: SqlChatTask): SqlChatStreamParams | null {
  if (!t.datasourceId) return null
  return {
    taskId: t.taskId,
    datasourceId: t.datasourceId,
    question: t.question,
    sessionId: t.sessionId || currentSessionId.value,
    model: t.model || selectedModel.value || undefined,
    autoExecute: autoExecute.value,
    tables: t.tables ? t.tables.split(",").filter(Boolean) : [],
  }
}

/**
 * 拉取某个会话的消息（服务端为准），并自动续接最后一条仍在跑的任务。
 */
async function loadMessages(sessionId: string) {
  let tasks: SqlChatTask[] = []
  try {
    tasks = await listTasks(sessionId)
  } catch (e: any) {
    console.warn("[sqlChat] 拉取历史任务失败:", e?.message)
    tasks = []
  }
  if (sessionId !== currentSessionId.value) return
  messages.splice(0, messages.length, ...tasks.flatMap(messagesFromTask))
  scrollToBottom(true)

  const last = tasks[tasks.length - 1]
  if (!last) return
  // 兜底：会话快照里没记住数据源（旧快照 / 另一个标签页建的会话）时，用最后一条任务的实际数据源。
  // 卡片上的「执行」按钮依赖它，缺了就会一片灰。
  if (!datasourceId.value && last.datasourceId) datasourceId.value = last.datasourceId
  if (!tables.value.length && last.tables) tables.value = last.tables.split(",").filter(Boolean)

  if (last.status !== "running") return
  const idx = messages.length - 1
  const params = paramsFromTask(last)
  if (!params) return
  closeStream(idx)
  const msg = messages[idx]
  msg.status = "streaming"
  msg.sql = newCard()
  isStreaming.value = true
  // 服务端会把已产生的事件重放一遍，所以这里不需要（也不能）先铺历史状态
  connectStream(idx, params)
}

/** 新建会话 */
function handleNewSession() {
  closeAllStreams()
  const id = "sql_" + Date.now() + "_" + Math.random().toString(36).slice(2, 6)
  sessions.value.push({ id, title: "新对话", datasourceId: datasourceId.value, tables: [] })
  currentSessionId.value = id
  messages.splice(0)
  tables.value = []
  inputText.value = ""
  isStreaming.value = false
  saveSessions()
}

/** 切换到指定会话 */
function handleSwitchSession(id: string) {
  if (id === currentSessionId.value) return
  closeAllStreams()
  saveSessions()
  const target = sessions.value.find((s) => s.id === id)
  if (!target) return
  currentSessionId.value = id
  messages.splice(0)
  tables.value = target.tables || []
  if (target.datasourceId) datasourceId.value = target.datasourceId
  isStreaming.value = false
  loadMessages(id)
}

/** 删除会话（连带删除其下所有任务） */
async function handleDeleteSession(id: string) {
  const wasCurrent = id === currentSessionId.value
  sessions.value = sessions.value.filter((s) => s.id !== id)
  try {
    const list = await listTasks(id)
    await Promise.all(list.map((t) => deleteTask(t.taskId)))
  } catch {
    /* 清不掉不影响本地移除 */
  }
  if (wasCurrent) {
    closeAllStreams()
    currentSessionId.value = ""
    messages.splice(0)
    if (sessions.value.length > 0) {
      handleSwitchSession(sessions.value[0].id)
    } else {
      handleNewSession()
    }
  }
  saveSessions()
}

/** 清空当前对话内容（同时清掉服务端任务，否则刷新就会"复活"） */
async function clearChat() {
  const sid = currentSessionId.value
  const snapshot = [...messages]
  messages.splice(0)
  try {
    const list = await listTasks(sid)
    await Promise.all(list.map((t) => deleteTask(t.taskId)))
  } catch {
    messages.push(...snapshot)
    ElMessage.error("清空失败，请稍后重试")
  }
}

// ==================== 模型与数据源 ====================

/**
 * 拉取可用对话模型。
 *
 * <p>用 {@code /sqlchat/models} 而不是 {@code /chat2/models}：后者给的是 ollama 模型名
 * （{@code qwen35-9b:latest}），而 {@code /stream?model=} 要的是 Spring Bean 名，
 * 选什么都匹配不上——表现就是「选了模型又被换成默认模型」。顺带把 embedding 模型
 * （qwen3-embedding 等，不能做对话）也从下拉里去掉。</p>
 */
async function fetchModels() {
  loadingModels.value = true
  modelLoadError.value = ""
  try {
    const catalog = await listChatModels()
    availableModels.value = catalog.models || []
    const names = availableModels.value.map((m) => m.name)
    const stored = localStorage.getItem(MODEL_KEY) || ""
    if (names.includes(stored)) {
      selectedModel.value = stored
    } else if (!names.includes(selectedModel.value)) {
      // 当前选择不是有效 Bean 名（也可能为空）→ 用后端真实生效的默认模型，而不是列表第一项
      selectedModel.value = catalog.defaultModel || names[0] || ""
    }
    localStorage.setItem(MODEL_KEY, selectedModel.value)
  } catch (e: any) {
    // 把原因写到下拉的空态文案里：列表为空的典型原因是 /sqlchat/models 404（后端太旧）
    modelLoadError.value = `模型目录加载失败：${e?.response?.status || e?.message || "未知错误"}`
    console.warn("[sqlChat] 获取模型列表失败:", e?.message)
  } finally {
    loadingModels.value = false
  }
}

/** 拉取数据源列表；后端未就绪时降级为空列表 */
async function loadDatasources() {
  loadingDs.value = true
  try {
    const list = await listDatasources()
    // 只提供启用态的数据源：停用项任何 /sqlchat 调用都会失败（计划 Task 18 Step 7 第 2 项）
    datasources.value = (Array.isArray(list) ? list : []).filter((d) => d.enabled)
    if (datasourceId.value && !datasources.value.some((d) => d.id === datasourceId.value)) {
      datasourceId.value = null
    }
  } catch (e: any) {
    datasources.value = []
    console.warn("[sqlChat] 获取数据源失败:", e?.message)
  } finally {
    loadingDs.value = false
  }
}

/** 切换数据源时失效已缓存的表结构 */
function onDatasourceChange() {
  schema.value = null
  schemaError.value = ""
  tables.value = []
  loadDatabases()
  const ds = datasources.value.find((d) => d.id === datasourceId.value)
  if (ds) ElMessage.info(`已切换到数据源「${ds.name}」`)
  saveSessions()
}

/**
 * 加载当前数据源的库列表。
 *
 * <p>默认只勾「有数据的库」：远程那个 OceanBase 租户里 icdpub(383 张) 与 im(2327 张)
 * 都是没有任何数据的空壳，默认全选会让注入预算被空表挤占。</p>
 */
async function loadDatabases() {
  if (!datasourceId.value) {
    databases.value = []
    selectedDatabases.value = []
    return
  }
  try {
    databases.value = await listDatabases(datasourceId.value)
    const names = databases.value.map((d) => d.name)
    let saved: string[] = []
    try {
      saved = JSON.parse(localStorage.getItem(DATABASES_KEY) || "[]")
    } catch {
      saved = []
    }
    const kept = (Array.isArray(saved) ? saved : []).filter((n) => names.includes(n))
    selectedDatabases.value = kept.length > 0
        ? kept
        : databases.value.filter((d) => d.hasData).map((d) => d.name)
  } catch (e: any) {
    databases.value = []
    selectedDatabases.value = []
    console.warn("[sqlChat] 加载数据库列表失败:", e?.message)
  }
}

function onDatabasesChange() {
  localStorage.setItem(DATABASES_KEY, JSON.stringify(selectedDatabases.value))
  schema.value = null
  tables.value = []
}

// ==================== Token 用量 ====================

async function refreshTokenUsage() {
  try {
    const res: any = await getTodayTokenUsage()
    todayTokens.value = res?.totalTokens || 0
  } catch {
    /* 忽略 */
  }
}

// ==================== 滚动 ====================

function isNearBottom(el: HTMLElement): boolean {
  return el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

function handleScroll() {
  const el = sessionContentRef.value
  if (el) autoScroll.value = isNearBottom(el)
}

function scrollToBottom(force = false) {
  if (!force && !autoScroll.value) return
  nextTick(() => {
    const el = sessionContentRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

// ==================== 输入区 ====================

function autoResize() {
  const el = textareaRef.value
  if (!el) return
  el.style.height = "auto"
  el.style.height = Math.min(el.scrollHeight, 120) + "px"
}

function handleKeydown(e: KeyboardEvent) {
  if (e.key === "Escape" && isStreaming.value) {
    stopStream()
    return
  }
  if (e.key === "Enter" && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    handleSend()
  }
}

// ==================== 卡片构造与渲染辅助 ====================

function newCard(): SqlCardState {
  return {
    steps: STEP_DEFS.map((d) => ({ key: d.key, name: d.name, status: "pending", show: false })),
    sql: "",
    evidence: [],
    confidence: null,
    status: "running",
    result: null,
    _editing: false,
    _running: false,
  }
}

function cardStatus(msg: SqlMsg): string {
  if (isStreaming.value && msg.status === "streaming") return "running"
  return msg.sql?.status === "done" ? "completed" : msg.sql?.status === "error" ? "failed" : "running"
}

function cardStatusText(msg: SqlMsg): string {
  if (isStreaming.value && msg.status === "streaming") return STATUS_TEXT.running
  return msg.sql?.status === "done" ? STATUS_TEXT.done : msg.sql?.status === "error" ? STATUS_TEXT.error : STATUS_TEXT.running
}

/** 结果集行 -> el-table 可用对象（列以 c0/c1 编址） */
function resultRows(res: ExecuteResult): Record<string, unknown>[] {
  return res.rows.map((r) => {
    const o: Record<string, unknown> = {}
    r.forEach((v, i) => (o["c" + i] = v))
    return o
  })
}

// ==================== SSE ====================

/** 把单个 SSE 事件应用到卡片上 */
function applyEvent(card: SqlCardState, ev: SqlChatEvent) {
  switch (ev.type) {
    case "step": {
      const st = card.steps.find((s) => s.key === ev.step)
      if (st) {
        st.status = ev.status === "done" ? "done" : "active"
        if (ev.content) st.content = ev.content
      }
      break
    }
    case "sql":
      card.sql += ev.delta
      break
    case "evidence":
      card.evidence = ev.items || []
      break
    case "confidence":
      card.confidence = { value: ev.value, level: ev.level, reason: ev.reason }
      break
    case "warning":
      card.warning = ev.message
      break
    case "error":
      card.error = ev.message
      break
    case "done":
      break
  }
}

/**
 * 建立（或续接）SSE 连接。
 *
 * <p>服务端在每次建连时都会把该任务已产生的事件**从头重放一遍**，所以每次 open 前必须先把卡片清空，
 * 否则重连时 SQL 增量会叠加、步骤会错乱。这也正是「刷新后能看到进度」的实现方式。</p>
 *
 * @param msgIndex 助手消息在 messages 中的下标
 * @param params 建连参数（含 taskId：同 id 即续接，不同 id 即新任务）
 */
function connectStream(msgIndex: number, params: SqlChatStreamParams) {
  const card = messages[msgIndex]?.sql
  if (!card) return
  closeStream(msgIndex)
  let retry = 0
  const conn: { es: EventSource | null; timer: number | null } = { es: null, timer: null }
  streamConns.set(msgIndex, conn)

  const finish = (status: "done" | "error") => {
    closeStream(msgIndex)
    const c = messages[msgIndex]?.sql
    if (c) {
      c.status = status
      c.steps.forEach((s) => {
        if (s.status === "active") s.status = "done"
      })
      const m = messages[msgIndex]
      if (m) m.status = status
    }
    isStreaming.value = false
  }

  /** 重放前复位卡片（服务端会重发全部事件） */
  const resetCard = () => {
    card.sql = ""
    card.evidence = []
    card.confidence = null
    card.warning = undefined
    card.error = undefined
    card.status = "running"
    card.steps.forEach((s) => {
      s.status = "pending"
      s.content = undefined
    })
  }

  const open = () => {
    resetCard()
    const es = new EventSource(buildStreamUrl(params))
    conn.es = es
    es.onmessage = (e: MessageEvent) => {
      retry = 0
      let ev: SqlChatEvent
      try {
        ev = JSON.parse(e.data)
      } catch {
        return
      }
      applyEvent(card, ev)
      if (ev.type === "done") {
        finish("done")
        return
      }
      if (ev.type === "error") {
        finish("error")
        return
      }
      scrollToBottom()
    }
    es.onerror = () => {
      es.close()
      conn.es = null
      if (!streamConns.has(msgIndex)) return
      if (card.status !== "running") return
      if (retry < MAX_RETRY) {
        retry++
        conn.timer = window.setTimeout(open, 1000)
      } else {
        card.error = card.error || "连接已中断，请重试"
        card.status = "error"
        finish("error")
      }
    }
  }

  open()
}

/** 关闭指定消息的 SSE 连接 */
function closeStream(msgIndex: number) {
  const conn = streamConns.get(msgIndex)
  if (!conn) return
  if (conn.es) conn.es.close()
  if (conn.timer !== null) window.clearTimeout(conn.timer)
  streamConns.delete(msgIndex)
}

/** 关闭全部连接（切换会话 / 卸载时调用） */
function closeAllStreams() {
  Array.from(streamConns.keys()).forEach(closeStream)
  isStreaming.value = false
}

/**
 * 用户手动停止流式生成。
 *
 * <p>必须显式通知后端：任务已经与连接解耦，光关掉 EventSource 后端还在跑。</p>
 */
function stopStream() {
  const activeIdx = messages.findIndex((m) => m.role === "assistant" && m.status === "streaming")
  if (activeIdx >= 0) {
    const taskId = messages[activeIdx].taskId
    closeStream(activeIdx)
    const card = messages[activeIdx].sql
    if (card) {
      card.status = "error"
      card.error = card.error || "已手动停止生成"
      card.steps.forEach((s) => {
        if (s.status === "active") s.status = "done"
      })
    }
    messages[activeIdx].status = "error"
    if (taskId) cancelTask(taskId).catch(() => {})
  } else {
    closeAllStreams()
  }
  isStreaming.value = false
}

// ==================== 发送 / 重新生成 ====================

async function handleSend() {
  const text = inputText.value.trim()
  if (!text || isStreaming.value) return
  if (!datasourceId.value) {
    ElMessage.warning("请先选择数据源")
    return
  }
  if (!currentSessionId.value) handleNewSession()
  const taskId = newTaskId()
  const userIndex = messages.length
  messages.push({ id: nextMsgId(), role: "user", content: text, status: "done" })
  messages.push({
    id: nextMsgId(),
    role: "assistant",
    content: "",
    question: text,
    taskId,
    status: "streaming",
    sql: newCard(),
  })
  inputText.value = ""
  autoResize()
  isStreaming.value = true
  autoScroll.value = true
  nameSession(text)
  saveSessions()
  scrollToBottom(true)
  connectStream(userIndex + 1, {
    taskId,
    datasourceId: datasourceId.value,
    question: text,
    sessionId: currentSessionId.value,
    model: selectedModel.value || undefined,
    autoExecute: autoExecute.value,
    tables: selectedTables.value,
    databases: selectedDatabases.value,
  })
}

/** 用首次提问给会话命名（顶栏 tab 标题） */
function nameSession(text: string) {
  const s = sessions.value.find((x) => x.id === currentSessionId.value)
  if (s && (!s.title || s.title === "新对话")) s.title = text.slice(0, 20)
}

/**
 * 重新生成：同一个 taskId 先删后建。
 *
 * <p>不换 id 是为了让「一条助手消息 = 一条任务记录」，否则每次重试都会在库里多出一条，
 * 刷新后同一提问就会出现多张卡片。</p>
 */
async function regenerate(msgIndex: number) {
  const msg = messages[msgIndex]
  if (!msg || !msg.question) return
  if (!datasourceId.value) {
    ElMessage.warning("请先选择数据源")
    return
  }
  if (!msg.taskId) msg.taskId = newTaskId()
  const taskId = msg.taskId
  closeStream(msgIndex)
  try {
    await deleteTask(taskId)
  } catch (e: any) {
    console.warn("[sqlChat] 删除旧任务失败，将直接重建:", e?.message)
  }
  if (msgIndex >= messages.length || messages[msgIndex] !== msg) return
  msg.sql = newCard()
  msg.status = "streaming"
  isStreaming.value = true
  connectStream(msgIndex, {
    taskId,
    datasourceId: datasourceId.value,
    question: msg.question,
    sessionId: currentSessionId.value,
    model: selectedModel.value || undefined,
    autoExecute: autoExecute.value,
    tables: selectedTables.value,
    databases: selectedDatabases.value,
  })
}

// ==================== SQL 操作 ====================

async function copySql(card: SqlCardState) {
  try {
    await navigator.clipboard.writeText(card.sql)
    ElMessage.success("已复制 SQL")
  } catch {
    ElMessage.error("复制失败，请手动选择")
  }
}

/** 执行 SQL；未开启自动执行时先弹确认框 */
async function runSql(msgIndex: number) {
  const card = messages[msgIndex]?.sql
  if (!card || !card.sql.trim() || !datasourceId.value) return
  const ds = datasources.value.find((d) => d.id === datasourceId.value)
  if (!autoExecute.value) {
    try {
      await ElMessageBox.confirm(
        `即将在「${ds?.name ?? "所选数据源"}」上执行 SQL，确认继续？`,
        "执行确认",
        { type: "warning", confirmButtonText: "执行", cancelButtonText: "取消" }
      )
    } catch {
      return
    }
  }
  card._running = true
  card.error = undefined
  try {
    card.result = await executeSql({ datasourceId: datasourceId.value, sql: card.sql, maxRows: MAX_ROWS })
    ElMessage.success(`查询完成，返回 ${card.result.rowCount} 行`)
  } catch (e: any) {
    card.error = e?.response?.data?.message || e?.message || "执行失败"
    card.result = null
  } finally {
    card._running = false
    saveSessions()
  }
}

// ==================== Schema 抽屉 ====================

function openSchema() {
  schemaDrawer.value = true
  if (!schema.value && !schemaLoading.value) loadSchema()
}

async function loadSchema() {
  if (!datasourceId.value) return
  schemaLoading.value = true
  schemaError.value = ""
  try {
    schema.value = await getDatasourceSchema(datasourceId.value, selectedDatabases.value)
  } catch (e: any) {
    schema.value = null
    schemaError.value = e?.response?.data?.message || e?.message || "加载表结构失败（后端接口未就绪）"
  } finally {
    schemaLoading.value = false
  }
}

/** 树数据：库 -> 表 -> 字段（多库时按库分组） */
const schemaTree = computed(() => {
  if (!schema.value) return []
  const byDb = new Map<string, SchemaTable[]>()
  for (const t of schema.value.tables) {
    const db = t.database || schema.value.databaseName || "-"
    if (!byDb.has(db)) byDb.set(db, [])
    byDb.get(db)!.push(t)
  }
  return [...byDb.entries()].map(([db, list]) => ({
    id: `db:${db}`,
    type: "database",
    label: `${db}（${list.length} 张表）`,
    children: list.map((t) => ({
      id: `${db}.${t.name}`,
      type: "table",
      // 无数据的表加个记号，避免被当成可查的数据表
      label: (t.hasData === false ? "○ " : "") + (t.comment ? `${t.name}（${t.comment}）` : t.name),
      children: t.columns.map((c) => ({
        id: `${db}.${t.name}.${c.name}`,
        type: "column",
        label: `${c.name}  ${c.type}${c.comment ? "  " + c.comment : ""}`,
      })),
    })),
  }))
})

/** 勾选变化：只收集表级节点（含半选父节点） */
function onSchemaCheck() {
  const tree = schemaTreeRef.value
  if (!tree) return
  const nodes: any[] = [...tree.getCheckedNodes(), ...tree.getHalfCheckedNodes()]
  tables.value = Array.from(new Set(nodes.filter((n) => n.type === "table").map((n) => n.id)))
  saveSessions()
}

function checkAll(checked: boolean) {
  const tree = schemaTreeRef.value
  if (!tree) return
  const all = (schema.value?.tables || []).map((t) => `${t.database || schema.value?.databaseName}.${t.name}`)
  tree.setCheckedKeys(checked ? all : [])
  onSchemaCheck()
}

// ==================== 数据源配置跳转 / 知识页跳转 ====================

/**
 * 跳到治理层「数据源与智能体配置」页。
 *
 * <p>注意：这里带的是 ChatSQL 自建数据源的自增 id，而配置页的 `dsId` 是注册表 `ds_id`；
 * 后端尚无两者映射（设计 §8.2 的收敛项），故该 query 目前是信息性的，配置页不会据此定位。</p>
 */
function gotoDatasourceConfig() {
  const id = datasourceId.value
  router.push({ path: "/data-qa/datasource", query: id ? { dsId: String(id) } : {} })
}

/**
 * 跳到知识库维护页定位命中的知识页。
 *
 * <p>后端 `wikiEvidence` 把 `name` 填成命中页的 **title**，只有 title 为空时才回退成 page path；
 * 因此「含 `/` 的串」才可当路径用。而 `/sql-chat` 本身不携带 `space`（数据源↔空间绑定在治理层，
 * 本页拿不到），故**不硬编码兜底空间名**——那会把用户送进错误或根本不存在的空间。</p>
 */
function gotoKnowledgePage(evidenceName: string) {
  const raw = (evidenceName || "").trim()
  if (!raw) {
    ElMessage.info("该证据无法定位知识页")
    return
  }
  const qs = route.query
  const space = typeof qs.space === "string" ? qs.space : ""
  if (!space) {
    ElMessage.info(`知识页「${raw}」：请在知识库页选择空间后查找该页标题`)
    router.push({ path: "/data-qa/knowledge" })
    return
  }
  if (!raw.includes("/")) {
    ElMessage.info(`「${raw}」是知识页标题，已跳到空间 ${space}，请在左侧定位该页`)
    router.push({ path: "/data-qa/knowledge", query: { space } })
    return
  }
  const path = raw.endsWith(".md") ? raw : `${raw}.md`
  router.push({ path: "/data-qa/knowledge", query: { space, path } })
}

// ==================== 生命周期 ====================

onMounted(async () => {
  loadSessionsFromStorage()
  fetchModels()
  loadDatasources()
  refreshTokenUsage()
  // 支持 /sql-chat?dsId=<ChatSQL 自建数据源 id> 直达预选
  const q = route.query.dsId
  if (typeof q === "string" && /^\d+$/.test(q)) datasourceId.value = Number(q)

  if (!currentSessionId.value) {
    handleNewSession()
    return
  }
  // 消息由服务端提供：历史任务重放 + 未完成任务自动续接
  await loadMessages(currentSessionId.value)
})

onBeforeUnmount(() => {
  // 只断开本地 SSE：后端任务会继续跑完并落库，下次打开还能续接
  closeAllStreams()
  saveSessions()
})

// 自动滚动（消息增长时）
watch(
  () => messages.length,
  () => scrollToBottom()
)

// 持久化所选模型：不存的话每次刷新都会被重置回默认模型（用户视角=「选了又自己换掉」）
watch(selectedModel, (v) => {
  if (v) localStorage.setItem(MODEL_KEY, v)
})

// 数据源变化（含从会话恢复、URL 直达）就重拉库列表：只靠 @change 拿不到非交互路径
watch(datasourceId, () => loadDatabases())

</script>

<style scoped>
/* ==================== 基础布局（对齐 AgentChat.vue） ==================== */
.agent-chat {
  height: 100%; display: flex; flex-direction: column;
  background: #fafafa; color: #1f2937;
  font-family: ui-sans-serif, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
}

/* ===== Session Top Bar ===== */
.session-topbar {
  height: 38px; flex-shrink: 0;
  background: #fff; border-bottom: 1px solid #e5e7eb;
  overflow: hidden;
}
.topbar-scroll {
  height: 100%; display: flex; align-items: center;
  gap: 2px; padding: 0 8px; overflow-x: auto;
  scrollbar-width: none;
}
.topbar-scroll::-webkit-scrollbar { display: none; }
.topbar-item {
  display: flex; align-items: center; gap: 4px;
  height: 26px; padding: 0 10px; border-radius: 4px;
  font-size: 12px; color: #6f6f6f; cursor: pointer;
  white-space: nowrap; flex-shrink: 0;
  transition: background .1s;
}
.topbar-item:hover { background: #f0f0f0; }
.topbar-item.active { background: #e8e8e8; color: #171717; font-weight: 500; }
.topbar-item-title { max-width: 140px; overflow: hidden; text-overflow: ellipsis; }
.topbar-item-del {
  display: none; align-items: center; justify-content: center;
  width: 14px; height: 14px; border-radius: 3px;
  border: none; background: transparent; color: #8f8f8f; cursor: pointer;
  flex-shrink: 0; padding: 0;
}
.topbar-item:hover .topbar-item-del { display: flex; }
.topbar-item-del:hover { background: #ddd; color: #6f6f6f; }
.topbar-new {
  display: flex; align-items: center; justify-content: center;
  width: 26px; height: 26px; border-radius: 4px;
  border: none; background: transparent; color: #8f8f8f; cursor: pointer;
  flex-shrink: 0; transition: background .1s;
}
.topbar-new:hover { background: #f0f0f0; color: #6f6f6f; }

/* ===== Toolbar ===== */
.agent-chat-toolbar {
  display: flex; align-items: center; justify-content: space-between;
  padding: 8px 16px; background: #fff;
  border-bottom: 1px solid #e5e7eb; flex-shrink: 0; gap: 8px;
}
.toolbar-left, .toolbar-right { display: flex; align-items: center; gap: 4px; flex-wrap: wrap; }
.token-usage {
  font-size: 12px; color: #9ca3af; margin-right: 8px;
  white-space: nowrap; user-select: none;
}

/* ===== Session ===== */
.session-turn { flex: 1; min-height: 0; display: flex; position: relative; }
.session-content {
  flex: 1; overflow-y: auto; overflow-x: hidden; scrollbar-width: none; width: 100%;
  padding: 20px 0 48px; word-break: break-word;
  scroll-behavior: smooth;
}
.session-content::-webkit-scrollbar { display: none; }

.empty-state {
  display: flex; flex-direction: column; align-items: center;
  justify-content: center; height: 100%; gap: 10px;
  max-width: 800px; margin: 0 auto; padding: 0 16px;
}
.empty-icon { opacity: .4; }
.empty-title { font-size: 15px; color: #171717; font-weight: 500; margin: 0; }
.empty-desc { font-size: 13px; color: #8f8f8f; margin: 0; }

/* ===== Messages ===== */
.msg-user {
  display: flex; justify-content: flex-end;
  max-width: 800px; margin: 0 auto; padding: 0 16px; width: 100%;
}
.msg-user-text {
  max-width: min(75%, 60ch); white-space: pre-wrap; word-break: break-word;
  background: #f3f4f6; border: 1px solid #e5e7eb;
  padding: 10px 16px; border-radius: 16px 16px 4px 16px;
  font-size: 15px; line-height: 1.6; color: #1f2937;
}
.msg-assistant {
  max-width: 800px; margin: 12px auto 0; padding: 0 16px; width: 100%;
  font-size: 15px; line-height: 1.75; color: #374151;
}

.assistant-thinking {
  display: flex; align-items: center; gap: 8px;
  color: #8f8f8f; font-size: 13px; padding: 4px 0;
}
.thinking-spinner {
  width: 15px; height: 15px; border: 2px solid #e5e5e5; border-top-color: #8f8f8f;
  border-radius: 50%; animation: spin .7s linear infinite; flex-shrink: 0;
}
@keyframes spin { to { transform: rotate(360deg); } }

/* ===== 工作流卡片（对齐 AgentChat.vue） ===== */
.workflow-card { background: #fff; border: 1px solid #e0e0e0; border-radius: 8px; padding: 20px; margin-bottom: 24px; }
.wf-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; padding-bottom: 10px; border-bottom: 1px solid #eee; }
.wf-title { font-size: 15px; font-weight: 600; color: #333; }
.wf-status { display: inline-block; padding: 2px 10px; border-radius: 12px; font-size: 12px; font-weight: bold; }
.wf-status-running { background: #d1ecf1; color: #0c5460; }
.wf-status-completed { background: #d4edda; color: #155724; }
.wf-status-failed { background: #f8d7da; color: #721c24; }
.wf-progress { display: flex; flex-direction: column; gap: 2px; margin-bottom: 10px; }
.wf-step-row { display: flex; flex-direction: column; }
.wf-step { display: flex; align-items: center; padding: 6px 0; font-size: 14px; color: #999; }
.wf-step.done { color: #28a745; }
.wf-step.active { color: #007bff; font-weight: bold; }
.wf-step-icon { width: 20px; height: 20px; border-radius: 50%; border: 2px solid #ccc; margin-right: 10px; flex-shrink: 0; text-align: center; line-height: 16px; font-size: 11px; }
.wf-step.done .wf-step-icon { background: #28a745; border-color: #28a745; color: #fff; }
.wf-step.active .wf-step-icon { border-color: #007bff; animation: wf-pulse 1.5s infinite; }
@keyframes wf-pulse { 0%,100% { box-shadow: 0 0 0 0 rgba(0,123,255,0.4); } 50% { box-shadow: 0 0 0 6px rgba(0,123,255,0); } }
.wf-step-name { flex: 1; min-width: 80px; }
.wf-step-body { margin-left: 30px; padding: 10px 14px; background: #f8f9fa; border-left: 2px solid #e0e0e0; font-size: 14px; color: #374151; white-space: normal; max-height: 300px; overflow-y: auto; border-radius: 0 4px 4px 0; line-height: 1.7; word-break: break-word; }
.wf-step-preview { cursor: pointer; color: #666; font-size: 13px; padding: 8px 14px; max-height: 80px; overflow: hidden; background: #fafafa; border-left-color: #ccc; }
.wf-step-preview:hover { background: #f0f0f0; }
.wf-step-toggle { margin-left: auto; font-size: 11px; color: #888; cursor: pointer; flex-shrink: 0; }
.wf-step-toggle:hover { color: #555; }
.wf-step-expand-hint { color: #888; }
.wf-step-collapse-btn { display: block; text-align: right; font-size: 12px; color: #999; cursor: pointer; margin-bottom: 6px; }
.wf-step-collapse-btn:hover { color: #555; }
.wf-thinking { color: #ff9800; font-size: 12px; }
.thinking-dot { animation: dotPulse 1.2s infinite; }
.thinking-dot:nth-child(2) { animation-delay: .2s; }
.thinking-dot:nth-child(3) { animation-delay: .4s; }
@keyframes dotPulse { 0%,20% { opacity: .2; } 50% { opacity: 1; } 80%,100% { opacity: .2; } }

/* ===== SQL 代码块 ===== */
.sql-block { margin-top: 4px; border: 1px solid #e0e0e0; border-radius: 8px; overflow: hidden; }
.sql-block-head {
  display: flex; align-items: center; gap: 10px;
  padding: 6px 10px; background: #f5f6f7; border-bottom: 1px solid #e0e0e0;
}
.sql-lang { font-size: 11px; font-weight: 700; letter-spacing: .5px; color: #6b7280; }
.sql-badge { padding: 1px 8px; border-radius: 10px; font-size: 11px; font-weight: 600; }
.sql-badge-high { background: #d4edda; color: #155724; }
.sql-badge-medium { background: #fff3cd; color: #856404; }
.sql-badge-low { background: #f8d7da; color: #721c24; }
.sql-block-ops { margin-left: auto; display: flex; align-items: center; }
.model-opt { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; }
.model-opt-hint { color: #9ca3af; font-size: 12px; flex-shrink: 0; }
.sql-code {
  margin: 0; padding: 14px 16px; background: #1e1e2e; color: #cdd6f4;
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 13px; line-height: 1.65; white-space: pre-wrap; word-break: break-word;
  max-height: 360px; overflow: auto;
}
.sql-editor {
  width: 100%; border: none; outline: none; resize: vertical; min-height: 120px;
  padding: 14px 16px; background: #1e1e2e; color: #cdd6f4;
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 13px; line-height: 1.65; box-sizing: border-box;
}
.sql-reason { margin-top: 8px; font-size: 12px; color: #8f8f8f; }
.sql-warning {
  margin-top: 10px; padding: 8px 12px; border-radius: 6px;
  background: #fffbe6; border: 1px solid #ffe58f; color: #856404; font-size: 13px;
}
.sql-error {
  display: flex; align-items: center; gap: 8px;
  margin-top: 10px; padding: 8px 12px; border-radius: 6px;
  background: #fef2f2; border: 1px solid #f5c2c0; color: #dc2626; font-size: 13px;
}

/* ===== 证据 ===== */
.sql-evidence { margin-top: 12px; }
.sql-evidence-row {
  display: flex; align-items: center; gap: 8px;
  padding: 5px 0; font-size: 13px; border-bottom: 1px dashed #eee;
}
.sql-evidence-row:last-child { border-bottom: none; }
.sql-evidence-kind {
  flex-shrink: 0; padding: 1px 6px; border-radius: 4px;
  background: #eef2ff; color: #4f46e5; font-size: 11px;
}
.sql-evidence-name { font-weight: 500; color: #333; }
.sql-evidence-src {
  flex-shrink: 0; padding: 1px 6px; border-radius: 4px;
  background: #f0f0f0; color: #6b7280; font-size: 11px;
}
.sql-evidence-src.manual { background: #e6f7e6; color: #286b28; }
.sql-evidence-detail { color: #888; font-size: 12px; }

/* ===== 执行结果 ===== */
.sql-result { margin-top: 14px; }
.sql-result-head { font-size: 12px; color: #6b7280; margin-bottom: 8px; }

/* ===== Prompt ===== */
.prompt-region { flex-shrink: 0; padding-top: 8px; }
.prompt-container { max-width: 800px; margin: 0 auto; padding: 0 16px 20px; }
.prompt-editor {
  display: flex; flex-direction: column; gap: 0;
  background: #fff; border: 1px solid #e5e7eb;
  border-radius: 12px; padding: 10px 14px;
  transition: border-color .15s, box-shadow .15s;
  box-shadow: 0 1px 3px rgba(0,0,0,.04);
}
.prompt-editor:hover { border-color: #d1d5db; }
.prompt-editor.focused { border-color: #2563eb; box-shadow: 0 0 0 3px rgba(37,99,235,.08); }
.prompt-textarea {
  width: 100%; border: none; outline: none; background: transparent;
  font-size: 15px; line-height: 1.6; resize: none; min-height: 26px;
  max-height: 120px; font-family: inherit; color: #1f2937;
}
.prompt-textarea::placeholder { color: #9ca3af; }
.prompt-textarea:disabled { opacity: .5; }
.prompt-actions { display: flex; align-items: center; justify-content: space-between; margin-top: 6px; }
.prompt-hint { font-size: 12px; color: #9ca3af; }
.send-btn {
  width: 30px; height: 30px; border-radius: 8px; border: 1px solid transparent;
  display: flex; align-items: center; justify-content: center;
  background: transparent; color: #9ca3af; cursor: pointer;
  flex-shrink: 0; transition: all .15s;
}
.send-btn:hover { background: #f3f4f6; color: #6b7280; }
.send-btn.primary { background: #2563eb; color: #fff; }
.send-btn.primary:hover { background: #1d4ed8; }
.send-btn:disabled { opacity: .4; cursor: not-allowed; }
.send-btn.stop { background: #ef4444; color: #fff; }
.send-btn.stop:hover { background: #dc2626; }

/* ===== 回到底部 ===== */
.jump-to-bottom {
  position: absolute; bottom: 16px; left: 50%; transform: translateX(-50%);
  display: flex; align-items: center; gap: 6px;
  padding: 6px 16px; border-radius: 20px;
  border: 1px solid #e5e7eb; background: #fff; color: #6b7280;
  font-size: 12px; cursor: pointer; box-shadow: 0 2px 8px rgba(0,0,0,.08);
  transition: all .15s; z-index: 10;
}
.jump-to-bottom:hover { background: #f9fafb; color: #1f2937; border-color: #d1d5db; }

/* ===== 抽屉 ===== */
.schema-header {
  display: flex; align-items: center; justify-content: space-between;
  gap: 8px; font-size: 13px; color: #374151; margin-bottom: 6px;
}
.schema-header-ops { display: flex; align-items: center; flex-shrink: 0; }
.schema-hint { font-size: 12px; color: #8f8f8f; margin-bottom: 10px; }
.schema-tree { font-size: 13px; }
.schema-empty { padding: 40px 0; text-align: center; color: #9ca3af; font-size: 13px; }
</style>
