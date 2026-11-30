<template>
  <div class="ch-container">
    <div class="ch-header">
      <h2 class="ch-title">对话历史</h2>
      <div class="ch-header-actions">
        <el-select v-model="typeFilter" placeholder="类型" style="width: 120px" @change="handleSearch">
          <el-option label="全部" value="" />
          <el-option label="普通对话" value="chat" />
          <el-option label="工作流" value="workflow" />
        </el-select>
        <el-input
          v-model="searchKeyword"
          placeholder="搜索会话内容..."
          clearable
          style="width: 220px"
          @clear="handleSearch"
          @keyup.enter="handleSearch"
        />
        <el-button @click="handleSearch">搜索</el-button>
      </div>
    </div>

    <div class="ch-body">
      <!-- 会话列表 -->
      <div class="ch-list" v-loading="loading">
        <el-empty v-if="sessions.length === 0 && !loading" description="暂无对话记录" />
        <div
          v-for="s in sessions"
          :key="s.sessionId"
          class="ch-item"
          :class="{ active: currentSessionId === s.sessionId }"
          @click="openSession(s)"
        >
          <div class="ch-item-top">
            <span class="ch-item-title">
              <el-icon v-if="s.hasWorkflow" class="ch-wf-icon" :size="14"><Cpu /></el-icon>
              {{ s.title || "对话" }}
            </span>
            <span class="ch-item-count">
              <el-tag v-if="s.hasWorkflow" size="small" :type="wfTagType(s.workflowStatus)" class="ch-wf-tag">
                {{ wfStatusText(s.workflowStatus) }}
              </el-tag>
              <span v-else>{{ s.messageCount }} 条</span>
            </span>
          </div>
          <div class="ch-item-preview">{{ s.preview || s.workflowRequirement || "" }}</div>
          <div class="ch-item-bottom">
            <span class="ch-item-time">{{ fmtDate(s.lastTime) }}</span>
            <el-button
              size="small"
              text
              type="danger"
              class="ch-item-del"
              @click.stop="handleDelete(s)"
            >删除</el-button>
          </div>
        </div>

        <div class="ch-pagination">
          <el-pagination
            v-model:current-page="pageNum"
            v-model:page-size="pageSize"
            :total="total"
            :page-sizes="[10, 20, 50]"
            layout="total, prev, pager, next, sizes"
            @change="fetchSessions"
          />
        </div>
      </div>

      <!-- 右侧详情 -->
      <div class="ch-detail" v-loading="detailLoading">
        <template v-if="currentType === 'workflow' && currentWorkflow">
          <!-- 工作流详情 -->
          <div class="ch-detail-header">
            <span class="ch-detail-title">
              <el-icon :size="14" style="margin-right: 4px"><Cpu /></el-icon>
              {{ wfStatusText(currentWorkflow.status) }} · 工作流详情
            </span>
            <el-button size="small" text type="primary" @click="currentType = 'messages'">查看对话消息</el-button>
          </div>
          <div class="ch-wf-body">
            <el-descriptions :column="1" border class="ch-wf-desc">
              <el-descriptions-item label="会话ID">{{ currentWorkflow.sessionId }}</el-descriptions-item>
              <el-descriptions-item label="线程ID">{{ currentWorkflow.threadId }}</el-descriptions-item>
              <el-descriptions-item label="轮次">{{ currentWorkflow.round }}</el-descriptions-item>
              <el-descriptions-item label="状态">
                <el-tag size="small" :type="wfTagType(currentWorkflow.status)">{{ wfStatusText(currentWorkflow.status) }}</el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="需求">
                <div class="ch-wf-req">{{ currentWorkflow.requirement || "-" }}</div>
              </el-descriptions-item>
              <el-descriptions-item label="审核决策">
                {{ reviewDecisionText(currentWorkflow.reviewDecision) }}
              </el-descriptions-item>
              <el-descriptions-item label="审核意见">{{ currentWorkflow.reviewComment || "-" }}</el-descriptions-item>
              <el-descriptions-item label="Token用量">
                {{ fmtTokens(currentWorkflow.promptTokens) }} / {{ fmtTokens(currentWorkflow.completionTokens) }}
              </el-descriptions-item>
              <el-descriptions-item label="耗时">
                {{ fmtDuration(currentWorkflow.totalDurationMs) }}
              </el-descriptions-item>
              <el-descriptions-item label="开始时间">{{ fmtDate(currentWorkflow.startTime) }}</el-descriptions-item>
              <el-descriptions-item label="结束时间">{{ fmtDate(currentWorkflow.endTime) }}</el-descriptions-item>
            </el-descriptions>

            <div class="ch-wf-section">
              <h4>需求拆解结果</h4>
              <pre class="ch-wf-code">{{ prettify(currentWorkflow.decompositionResult) }}</pre>
            </div>

            <div class="ch-wf-section">
              <h4>并行推理结果</h4>
              <pre class="ch-wf-code">{{ prettify(currentWorkflow.reasoningResult) }}</pre>
            </div>

            <div class="ch-wf-section" v-if="currentWorkflow.codegenFiles">
              <h4>代码生成文件</h4>
              <pre class="ch-wf-code">{{ prettify(currentWorkflow.codegenFiles) }}</pre>
            </div>

            <div class="ch-wf-section" v-if="currentWorkflow.workflowMessage">
              <h4>结束消息</h4>
              <div class="ch-wf-msg">{{ currentWorkflow.workflowMessage }}</div>
            </div>
          </div>
        </template>

        <template v-else-if="messages.length > 0">
          <!-- 普通对话消息 -->
          <div class="ch-detail-header">
            <span class="ch-detail-title">{{ currentTitle }}</span>
            <div>
              <el-button v-if="hasWorkflow" size="small" text type="primary" @click="loadWorkflowDetail(currentSessionId)">查看工作流详情</el-button>
              <el-button size="small" text type="danger" @click="handleDeleteCurrent">删除该会话</el-button>
            </div>
          </div>
          <div class="ch-detail-body">
            <!-- 工作流回答卡片 -->
            <div v-if="hasWorkflow" class="ch-wf-card" @click="loadWorkflowDetail(currentSessionId)">
              <div class="ch-wf-card-top">
                <span class="ch-wf-card-title">
                  <el-icon :size="14"><Cpu /></el-icon>
                  智能体工作流
                </span>
                <el-tag size="small" :type="wfTagType(currentWorkflow?.status || sessionWorkflowStatus)">{{ wfStatusText(currentWorkflow?.status || sessionWorkflowStatus) }}</el-tag>
              </div>
              <div class="ch-wf-card-req">{{ currentWorkflow?.requirement || sessionRequirement || currentTitle }}</div>
              <div class="ch-wf-card-footer">
                <span>{{ wfStatusText(currentWorkflow?.status || sessionWorkflowStatus) }} · {{ currentWorkflow ? fmtDate(currentWorkflow.endTime) : "" }}</span>
                <el-button size="small" text type="primary">点击查看详情 →</el-button>
              </div>
            </div>

            <div
              v-for="(m, i) in messages"
              :key="i"
              class="ch-msg"
              :class="m.role === 'user' ? 'ch-msg-user' : 'ch-msg-assistant'"
            >
              <div class="ch-msg-label">
                {{ m.role === "user" ? "用户" : "AI" }}
                <span v-if="m.modelName" class="ch-msg-model">{{ m.modelName }}</span>
                <span class="ch-msg-time">{{ fmtTime(m.createTime) }}</span>
              </div>
              <div class="ch-msg-content">{{ m.content }}</div>
            </div>
          </div>
        </template>
        <el-empty v-else-if="!detailLoading" description="选择左侧会话查看详情" />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ElMessage, ElMessageBox } from "element-plus"
import { Cpu } from "@element-plus/icons-vue"
import { getConversation, getConversationSessions, deleteConversation, getWorkflowRecords } from "@/api/ChatApi"

interface SessionRow {
  sessionId: string
  title: string
  preview: string
  messageCount: number
  lastTime: string
  firstTime: string
  hasWorkflow?: boolean
  workflowStatus?: string
  workflowThreadId?: string
  workflowRounds?: number
  workflowRequirement?: string
}

interface MessageRow {
  id: number
  sessionId: string
  role: string
  content: string
  modelName: string
  createTime: string
}

interface WorkflowRow {
  id: number
  sessionId: string
  threadId: string
  round: number
  requirement: string
  status: string
  decompositionResult: string
  reasoningResult: string
  reviewDecision: string
  reviewComment: string
  codegenFiles: string
  promptTokens: number
  completionTokens: number
  totalDurationMs: number
  workflowMessage: string
  startTime: string
  endTime: string
}

const loading = ref(false)
const detailLoading = ref(false)
const sessions = ref<SessionRow[]>([])
const messages = ref<MessageRow[]>([])
const pageNum = ref(1)
const pageSize = ref(10)
const total = ref(0)
const searchKeyword = ref("")
const typeFilter = ref("")
const currentSessionId = ref<string>("")
const currentTitle = ref("")
const hasWorkflow = ref(false)
const currentType = ref<"messages" | "workflow">("messages")
const currentWorkflow = ref<WorkflowRow | null>(null)
const sessionWorkflowStatus = ref("")
const sessionRequirement = ref("")

function fmtDate(v: string | null | undefined): string {
  if (!v) return ""
  const d = new Date(v)
  if (isNaN(d.getTime())) return String(v)
  const pad = (n: number) => String(n).padStart(2, "0")
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function fmtTime(v: string | null | undefined): string {
  if (!v) return ""
  const d = new Date(v)
  if (isNaN(d.getTime())) return String(v)
  const pad = (n: number) => String(n).padStart(2, "0")
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

function wfStatusText(s?: string): string {
  const map: Record<string, string> = {
    RUNNING: "运行中",
    WAITING_REVIEW: "待审核",
    COMPLETED: "已完成",
    TERMINATED: "已终止",
    FAILED: "失败",
    APPROVED: "已通过",
    SENT_BACK: "已退回",
  }
  return (s && map[s]) || s || "未知"
}

function wfTagType(s?: string): "primary" | "success" | "warning" | "danger" | "info" {
  switch (s) {
    case "COMPLETED":
    case "APPROVED":
      return "success"
    case "RUNNING":
    case "WAITING_REVIEW":
      return "warning"
    case "FAILED":
      return "danger"
    case "TERMINATED":
      return "info"
    default:
      return "primary"
  }
}

function reviewDecisionText(d?: string): string {
  const map: Record<string, string> = { APPROVED: "通过", SENT_BACK: "退回", TERMINATED: "终止" }
  return (d && map[d]) || d || "-"
}

function fmtTokens(n?: number): string {
  if (n == null) return "0"
  return n.toLocaleString()
}

function fmtDuration(ms?: number): string {
  if (!ms) return "0 ms"
  if (ms < 1000) return `${ms} ms`
  return `${(ms / 1000).toFixed(1)} s`
}

function prettify(s?: string): string {
  if (!s) return "-"
  try {
    return JSON.stringify(JSON.parse(s), null, 2)
  } catch {
    return s
  }
}

async function fetchSessions() {
  loading.value = true
  try {
    const res: any = await getConversationSessions(pageNum.value, pageSize.value, {
      keyword: searchKeyword.value || undefined,
      type: typeFilter.value as any || undefined,
    })
    if (res && res.records) {
      sessions.value = res.records
      total.value = res.total
    }
  } catch (_e) {
    ElMessage.error("加载会话列表失败")
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  pageNum.value = 1
  fetchSessions()
}

async function openSession(s: SessionRow) {
  currentSessionId.value = s.sessionId
  currentTitle.value = s.title || "对话"
  hasWorkflow.value = !!s.hasWorkflow
  sessionWorkflowStatus.value = s.workflowStatus || ""
  sessionRequirement.value = s.workflowRequirement || ""
  detailLoading.value = true
  messages.value = []
  currentWorkflow.value = null
  currentType.value = "messages"
  try {
    const res: any = await getConversation(s.sessionId)
    messages.value = res || []
    // 若会话含工作流，预加载工作流详情（供卡片展示，但不自动切换视图）
    if (s.hasWorkflow) {
      await loadWorkflowDetail(s.sessionId)
    }
    currentType.value = "messages"
  } catch (_e) {
    ElMessage.error("加载详情失败")
  } finally {
    detailLoading.value = false
  }
}

async function loadWorkflowDetail(sessionId: string, switchView = true) {
  try {
    const res: any = await getWorkflowRecords(sessionId)
    const list = res || []
    if (list.length > 0) {
      currentWorkflow.value = list[list.length - 1]
      if (switchView) {
        currentType.value = "workflow"
      }
    }
  } catch (_e) {
    ElMessage.error("加载工作流详情失败")
  }
}

async function handleDelete(s: SessionRow) {
  try {
    await ElMessageBox.confirm(`确定删除会话「${s.title || "对话"}」吗？`, "删除确认", {
      type: "warning",
      confirmButtonText: "删除",
      cancelButtonText: "取消",
    })
  } catch {
    return
  }
  try {
    await deleteConversation(s.sessionId)
    ElMessage.success("已删除")
    if (currentSessionId.value === s.sessionId) {
      currentSessionId.value = ""
      currentTitle.value = ""
      messages.value = []
      currentWorkflow.value = null
      hasWorkflow.value = false
    }
    fetchSessions()
  } catch (_e) {
    ElMessage.error("删除失败")
  }
}

function handleDeleteCurrent() {
  const s = sessions.value.find(x => x.sessionId === currentSessionId.value)
  if (s) handleDelete(s)
}

onMounted(() => {
  fetchSessions()
})
</script>

<style scoped lang="less">
.ch-container {
  padding: 20px 24px;
  max-width: 1400px;
  margin: 0 auto;
  height: calc(100vh - 68px);
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
}

.ch-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;

  .ch-title {
    margin: 0;
    font-size: 20px;
    font-weight: 600;
    color: #1f2937;
  }
}

.ch-body {
  flex: 1;
  display: flex;
  gap: 16px;
  overflow: hidden;
}

.ch-list {
  width: 340px;
  flex-shrink: 0;
  background: #fff;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 12px;
  overflow-y: auto;
}

.ch-item {
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 6px;
  transition: background 0.15s;

  &:hover {
    background: #f3f4f6;
  }

  &.active {
    background: #eff6ff;
    border: 1px solid #bfdbfe;
  }

  .ch-item-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;

    .ch-item-title {
      font-size: 14px;
      font-weight: 600;
      color: #1f2937;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      flex: 1;
      display: flex;
      align-items: center;
      gap: 4px;

      .ch-wf-icon {
        color: #8b5cf6;
        flex-shrink: 0;
      }
    }

    .ch-item-count {
      font-size: 12px;
      color: #9ca3af;
      flex-shrink: 0;

      .ch-wf-tag {
        margin-left: 0;
      }
    }
  }

  .ch-item-preview {
    font-size: 12px;
    color: #6b7280;
    margin-top: 4px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .ch-item-bottom {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-top: 4px;

    .ch-item-time {
      font-size: 12px;
      color: #9ca3af;
    }

    .ch-item-del {
      visibility: hidden;
      padding: 0 4px;
    }
  }

  &:hover .ch-item-del {
    visibility: visible;
  }
}

.ch-pagination {
  margin-top: 12px;
  display: flex;
  justify-content: flex-end;
}

.ch-detail {
  flex: 1;
  background: #fff;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.ch-detail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-bottom: 1px solid #e5e7eb;

  .ch-detail-title {
    font-size: 15px;
    font-weight: 600;
    color: #1f2937;
    display: flex;
    align-items: center;
  }
}

.ch-detail-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
}

.ch-msg {
  margin-bottom: 14px;

  &.ch-msg-user {
    .ch-msg-label { color: #2563eb; }
  }

  &.ch-msg-assistant {
    .ch-msg-label { color: #10b981; }
  }

  .ch-msg-label {
    font-size: 12px;
    font-weight: 600;
    margin-bottom: 4px;

    .ch-msg-model {
      margin-left: 8px;
      color: #9ca3af;
      font-weight: 400;
    }

    .ch-msg-time {
      margin-left: 8px;
      color: #d1d5db;
      font-weight: 400;
    }
  }

.ch-msg-content {
  font-size: 14px;
  color: #374151;
  background: #f9fafb;
  border-radius: 6px;
  padding: 10px 12px;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.6;
}

/* 工作流回答卡片（对话消息视图内） */
.ch-wf-card {
  border: 1px solid #ddd6fe;
  border-radius: 8px;
  padding: 14px 16px;
  margin-bottom: 16px;
  cursor: pointer;
  background: linear-gradient(135deg, #faf5ff 0%, #ffffff 60%);
  transition: box-shadow 0.15s, border-color 0.15s;

  &:hover {
    box-shadow: 0 2px 10px rgba(139, 92, 246, 0.12);
    border-color: #a78bfa;
  }

  .ch-wf-card-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 8px;

    .ch-wf-card-title {
      display: flex;
      align-items: center;
      gap: 6px;
      font-size: 14px;
      font-weight: 600;
      color: #6d28d9;
    }
  }

  .ch-wf-card-req {
    font-size: 13px;
    color: #4b5563;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    margin-bottom: 8px;
    white-space: pre-wrap;
    word-break: break-word;
  }

  .ch-wf-card-footer {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;
    color: #9ca3af;
  }
}
}

/* 工作流详情 */
.ch-wf-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
}

.ch-wf-desc {
  margin-bottom: 20px;

  :deep(.el-descriptions__label) {
    width: 110px;
  }
}

.ch-wf-req {
  white-space: pre-wrap;
  word-break: break-word;
}

.ch-wf-section {
  margin-bottom: 18px;

  h4 {
    font-size: 14px;
    font-weight: 600;
    color: #374151;
    margin: 0 0 8px;
    padding-bottom: 6px;
    border-bottom: 1px solid #f3f4f6;
  }

  .ch-wf-code {
    font-size: 13px;
    color: #374151;
    background: #f9fafb;
    border-radius: 6px;
    padding: 10px 12px;
    white-space: pre-wrap;
    word-break: break-word;
    line-height: 1.6;
    max-height: 320px;
    overflow-y: auto;
    margin: 0;
  }

  .ch-wf-msg {
    font-size: 14px;
    color: #374151;
    background: #f9fafb;
    border-radius: 6px;
    padding: 10px 12px;
    white-space: pre-wrap;
    word-break: break-word;
    line-height: 1.6;
  }
}
</style>
