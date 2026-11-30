<template>
  <div class="wl-container">
    <div class="wl-header">
      <h2 class="wl-title">工作流查询</h2>
      <div class="wl-filters">
        <el-select v-model="statusFilter" placeholder="状态筛选" clearable style="width: 130px" @change="handleFilter">
          <el-option label="运行中" value="RUNNING" />
          <el-option label="待审核" value="WAITING_REVIEW" />
          <el-option label="已完成" value="COMPLETED" />
          <el-option label="已终止" value="TERMINATED" />
          <el-option label="失败" value="FAILED" />
        </el-select>
        <el-input
          v-model="keyword"
          placeholder="搜索需求内容..."
          clearable
          style="width: 220px"
          @clear="handleFilter"
          @keyup.enter="handleFilter"
        />
        <el-button @click="handleFilter">搜索</el-button>
      </div>
    </div>

    <div class="wl-list" v-loading="loading">
      <el-empty v-if="workflows.length === 0 && !loading" description="暂无工作流记录" />
      <div v-for="wf in workflows" :key="wf.threadId" class="wl-card">
        <div class="wl-card-header">
          <span class="wl-status" :class="'wl-status-' + (wf.status || '').toLowerCase()">{{ statusText(wf.status) }}</span>
          <span class="wl-time">{{ fmtDate(wf.createTime) }}</span>
        </div>
        <div class="wl-question">
          <span class="wl-label">问题</span>
          <div class="wl-text">{{ wf.requirement || "-" }}</div>
        </div>

        <div v-if="wf.workflowMessage" class="wl-row">
          <span class="wl-label">结果</span>
          <span class="wl-text">{{ wf.workflowMessage }}</span>
        </div>

        <!-- 代码包下载 / 部署 -->
        <div class="wl-actions">
          <el-button type="primary" size="small" @click="downloadCode(wf)">📥 下载代码包</el-button>
          <el-button type="success" size="small" @click="deploy(wf)">🚀 运行部署</el-button>
          <el-button type="info" size="small" @click="openDetail(wf)">📋 查看详情</el-button>
        </div>
      </div>

      <div class="wl-pagination">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, prev, pager, next, sizes"
          @change="fetchList"
        />
      </div>
    </div>

    <!-- 详情抽屉 -->
    <el-drawer v-model="detailVisible" size="60%" title="工作流详情">
      <div v-loading="detailLoading" class="wl-detail">
        <template v-if="detailRecord">
          <!-- 操作栏：RUNNING / FAILED 可恢复执行 -->
          <div class="wl-detail-actions">
            <el-button
              v-if="canRecover(detailRecord.status)"
              type="warning"
              size="small"
              :loading="recovering"
              @click="recover(detailRecord)"
            >🔄 恢复执行</el-button>
            <el-button
              v-if="canRecover(detailRecord.status)"
              size="small"
              @click="refreshDetail"
            >刷新状态</el-button>
          </div>
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="线程ID">{{ detailRecord.threadId }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag size="small" :type="tagType(detailRecord.status)">{{ statusText(detailRecord.status) }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="轮次">{{ detailRecord.round }}</el-descriptions-item>
            <el-descriptions-item label="需求">
              <pre class="wl-pre">{{ detailRecord.requirement || "-" }}</pre>
            </el-descriptions-item>
            <el-descriptions-item label="审核决策">{{ decisionText(detailRecord.reviewDecision) }}</el-descriptions-item>
            <el-descriptions-item label="审核意见">{{ detailRecord.reviewComment || "-" }}</el-descriptions-item>
            <el-descriptions-item label="Token 用量">
              输入 {{ detailRecord.promptTokens || 0 }} / 输出 {{ detailRecord.completionTokens || 0 }}
            </el-descriptions-item>
            <el-descriptions-item label="耗时">{{ fmtDuration(detailRecord.totalDurationMs) }}</el-descriptions-item>
            <el-descriptions-item label="开始时间">{{ fmtDate(detailRecord.startTime) }}</el-descriptions-item>
            <el-descriptions-item label="结束时间">{{ fmtDate(detailRecord.endTime) }}</el-descriptions-item>
            <el-descriptions-item label="结束消息">
              <pre class="wl-pre">{{ detailRecord.workflowMessage || "-" }}</pre>
            </el-descriptions-item>
          </el-descriptions>

          <div class="wl-section">
            <h4>需求拆解结果</h4>
            <pre class="wl-pre">{{ prettify(detailRecord.decompositionResult) }}</pre>
          </div>
          <div class="wl-section">
            <h4>并行推理结果</h4>
            <pre class="wl-pre">{{ prettify(detailRecord.reasoningResult) }}</pre>
          </div>
          <div class="wl-section" v-if="detailRecord.codegenFiles">
            <h4>代码生成文件</h4>
            <pre class="wl-pre">{{ prettify(detailRecord.codegenFiles) }}</pre>
          </div>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ElMessage, ElMessageBox } from "element-plus"
import { saveAs } from "file-saver"
import {
  getWorkflowList,
  getWorkflowRecordByThread,
  downloadWorkflowCode,
  deployProjectApi,
} from "@/api/ChatApi"
import { recoverWorkflowApi } from "@/api/WorkflowApi"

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
  createTime: string
}

interface WorkflowDetail {
  id: number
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
const workflows = ref<WorkflowRow[]>([])
const pageNum = ref(1)
const pageSize = ref(10)
const total = ref(0)
const statusFilter = ref("")
const keyword = ref("")
const detailVisible = ref(false)
const detailRecord = ref<WorkflowDetail | null>(null)
const recovering = ref(false)

function statusText(s?: string): string {
  const map: Record<string, string> = {
    RUNNING: "运行中", WAITING_REVIEW: "待审核", COMPLETED: "已完成",
    TERMINATED: "已终止", FAILED: "失败", APPROVED: "已通过", SENT_BACK: "已退回",
  }
  return (s && map[s]) || s || "未知"
}

function tagType(s?: string): "primary" | "success" | "warning" | "danger" | "info" {
  switch (s) {
    case "COMPLETED": case "APPROVED": return "success"
    case "RUNNING": case "WAITING_REVIEW": return "warning"
    case "FAILED": return "danger"
    case "TERMINATED": return "info"
    default: return "primary"
  }
}

function decisionText(d?: string): string {
  const map: Record<string, string> = { APPROVED: "通过", SENT_BACK: "退回", TERMINATED: "终止" }
  return (d && map[d]) || d || "-"
}

function fmtDate(v?: string | null): string {
  if (!v) return ""
  const d = new Date(v)
  if (isNaN(d.getTime())) return String(v)
  const pad = (n: number) => String(n).padStart(2, "0")
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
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

async function fetchList() {
  loading.value = true
  try {
    const res: any = await getWorkflowList({
      page: pageNum.value,
      pageSize: pageSize.value,
      status: statusFilter.value || undefined,
      keyword: keyword.value || undefined,
    })
    if (res) {
      workflows.value = res.records || []
      total.value = res.total || 0
    }
  } catch (_e) {
    ElMessage.error("加载工作流列表失败")
  } finally {
    loading.value = false
  }
}

function handleFilter() {
  pageNum.value = 1
  fetchList()
}

async function downloadCode(wf: WorkflowRow) {
  try {
    const blob: any = await downloadWorkflowCode([wf.threadId])
    saveAs(blob, `workflow-${wf.threadId}.zip`)
  } catch (_e) {
    ElMessage.error("下载失败，可能代码包不存在")
  }
}

async function deploy(wf: WorkflowRow) {
  try {
    const res: any = await deployProjectApi(wf.threadId)
    const data = res?.data || res
    if (data?.success) {
      ElMessage.success(`部署成功！${data.url || ""}`)
    } else if (data?.dockerAvailable === false) {
      ElMessage.warning(data?.message || "Docker 未安装")
    } else {
      ElMessage.error(data?.message || "部署失败")
    }
  } catch (_e) {
    ElMessage.error("部署失败")
  }
}

async function openDetail(wf: WorkflowRow) {
  detailVisible.value = true
  detailLoading.value = true
  detailRecord.value = null
  try {
    const res: any = await getWorkflowRecordByThread(wf.threadId)
    detailRecord.value = res || null
  } catch (_e) {
    ElMessage.error("加载工作流详情失败")
  } finally {
    detailLoading.value = false
  }
}

/** 执行中 / 失败状态可恢复执行 */
function canRecover(status?: string): boolean {
  return status === "RUNNING" || status === "FAILED"
}

async function refreshDetail() {
  if (!detailRecord.value) return
  detailLoading.value = true
  try {
    const res: any = await getWorkflowRecordByThread(detailRecord.value.threadId)
    if (res) detailRecord.value = res
    // 同步更新列表中的状态
    const row = workflows.value.find(w => w.threadId === detailRecord.value!.threadId)
    if (row && res?.status) row.status = res.status
  } catch (_e) {
    ElMessage.error("刷新状态失败")
  } finally {
    detailLoading.value = false
  }
}

async function recover(wf: WorkflowDetail) {
  try {
    await ElMessageBox.confirm(
      `确定从 checkpoint 恢复执行该工作流吗？\n线程ID: ${wf.threadId}`,
      "恢复执行",
      { type: "warning", confirmButtonText: "恢复", cancelButtonText: "取消" }
    )
  } catch {
    return
  }
  recovering.value = true
  try {
    const res: any = await recoverWorkflowApi(wf.threadId)
    if (res && res.status === "RUNNING") {
      ElMessage.success(res.message || "工作流已恢复执行")
      // 更新详情与列表状态为 RUNNING
      const row = workflows.value.find(w => w.threadId === wf.threadId)
      if (row) row.status = "RUNNING"
      wf.status = "RUNNING"
    } else {
      ElMessage.error(res?.message || "恢复执行失败")
    }
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || e?.message || "恢复执行失败")
  } finally {
    recovering.value = false
  }
}

onMounted(() => {
  fetchList()
})
</script>

<style scoped lang="less">
.wl-container {
  padding: 20px 24px;
  max-width: 1200px;
  margin: 0 auto;
  height: calc(100vh - 68px);
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
}

.wl-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;

  .wl-title {
    margin: 0;
    font-size: 20px;
    font-weight: 600;
    color: #1f2937;
  }

  .wl-filters {
    display: flex;
    gap: 8px;
  }
}

.wl-list {
  flex: 1;
  overflow-y: auto;
}

.wl-card {
  background: #fff;
  border: 1px solid #e5e7eb;
  border-radius: 8px;
  padding: 16px;
  margin-bottom: 12px;
  transition: box-shadow 0.15s;

  &:hover {
    box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
  }

  .wl-card-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 10px;

    .wl-status {
      font-size: 12px;
      font-weight: 600;
      padding: 2px 8px;
      border-radius: 4px;

      &.wl-status-running { background: #fef3c7; color: #d97706; }
      &.wl-status-waiting_review { background: #fef3c7; color: #d97706; }
      &.wl-status-completed { background: #d1fae5; color: #059669; }
      &.wl-status-approved { background: #d1fae5; color: #059669; }
      &.wl-status-failed { background: #fee2e2; color: #dc2626; }
      &.wl-status-terminated { background: #f3f4f6; color: #6b7280; }
    }

    .wl-time {
      font-size: 12px;
      color: #9ca3af;
    }
  }

  .wl-question {
    margin-bottom: 8px;

    .wl-label {
      font-size: 12px;
      font-weight: 600;
      color: #6b7280;
      margin-right: 8px;
    }

    .wl-text {
      font-size: 14px;
      color: #1f2937;
      white-space: pre-wrap;
      word-break: break-word;
    }
  }

  .wl-row {
    display: flex;
    margin-bottom: 8px;

    .wl-label {
      font-size: 12px;
      font-weight: 600;
      color: #6b7280;
      width: 40px;
      flex-shrink: 0;
    }

    .wl-text {
      font-size: 13px;
      color: #374151;
    }
  }

  .wl-actions {
    display: flex;
    gap: 8px;
    margin-top: 12px;
  }
}

.wl-pagination {
  margin-top: 12px;
  display: flex;
  justify-content: flex-end;
}

.wl-detail {
  .wl-detail-actions {
    display: flex;
    gap: 8px;
    margin-bottom: 14px;
  }

  .wl-section {
    margin-top: 18px;

    h4 {
      font-size: 14px;
      font-weight: 600;
      color: #374151;
      margin: 0 0 8px;
      padding-bottom: 6px;
      border-bottom: 1px solid #f3f4f6;
    }
  }

  .wl-pre {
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
}
</style>
