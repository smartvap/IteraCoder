<template>
  <el-drawer
    :model-value="modelValue"
    title="知识库任务"
    size="560px"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <el-empty v-if="tasks.length === 0" description="暂无任务" />
    <div v-for="t in tasks" :key="t.task_id" class="tp-item">
      <div class="tp-head">
        <el-tag size="small" :type="statusType(t.status)">{{ statusLabel(t.status) }}</el-tag>
        <span class="tp-kind">{{ t.kind === "upload" ? "导入文档" : "增量同步" }}</span>
        <span class="tp-space">{{ t.space }}</span>
        <span class="tp-time">{{ t.created_at }}</span>
      </div>

      <div v-if="t.status === 'running'" class="tp-running">
        <el-progress :indeterminate="true" :percentage="0" :show-text="false" />
        <span class="tp-hint">后台执行中（文档 embedding 较慢，请稍候）</span>
      </div>

      <div v-else-if="t.status === 'error'" class="tp-error">
        <el-alert type="error" :closable="false" :title="t.error || '任务失败'" />
        <el-button size="small" type="primary" plain class="tp-retry" @click="emit('retry', t)">
          覆盖重试
        </el-button>
      </div>

      <div v-else-if="syncResult(t)" class="tp-sync">
        <el-descriptions :column="2" size="small" border>
          <el-descriptions-item label="新增">{{ syncResult(t)!.added?.length || 0 }}</el-descriptions-item>
          <el-descriptions-item label="更新">{{ syncResult(t)!.updated?.length || 0 }}</el-descriptions-item>
          <el-descriptions-item label="删除">{{ syncResult(t)!.deleted?.length || 0 }}</el-descriptions-item>
          <el-descriptions-item label="跳过">{{ syncResult(t)!.skipped || 0 }}</el-descriptions-item>
        </el-descriptions>
        <el-collapse v-if="syncResult(t)!.errors?.length" class="tp-collapse">
          <el-collapse-item :title="`错误 ${syncResult(t)!.errors!.length} 条`">
            <div v-for="(e, i) in syncResult(t)!.errors" :key="i" class="tp-line">{{ e }}</div>
          </el-collapse-item>
        </el-collapse>
      </div>

      <div v-else-if="uploadResult(t)" class="tp-upload">
        <el-descriptions :column="1" size="small" border>
          <el-descriptions-item label="页面">{{ uploadResult(t)!.path }}</el-descriptions-item>
          <el-descriptions-item label="分块数">{{ uploadResult(t)!.chunk_count ?? 0 }}</el-descriptions-item>
          <el-descriptions-item label="新建/覆盖">
            {{ uploadResult(t)!.created ? "新建" : "覆盖" }}
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, onUnmounted } from "vue"
import {
  getTask, type WikiTask, type WikiSyncResult, type WikiUploadResult,
} from "@/api/KnowledgeApi"

defineProps<{ modelValue: boolean; space?: string }>()
const emit = defineEmits<{
  (e: "update:modelValue", v: boolean): void
  (e: "retry", t: WikiTask): void
}>()

const tasks = ref<WikiTask[]>([])
const timers = ref<Record<string, number>>({})

function statusLabel(s?: string) {
  return s === "completed" ? "已完成" : s === "error" ? "失败" : "执行中"
}
function statusType(s?: string) {
  return s === "completed" ? "success" : s === "error" ? "danger" : "warning"
}
function syncResult(t: WikiTask): WikiSyncResult | null {
  const r: any = t.result
  return r && (r.added || r.updated || r.deleted || r.skipped != null) ? (r as WikiSyncResult) : null
}
function uploadResult(t: WikiTask): WikiUploadResult | null {
  const r: any = t.result
  return r && r.path ? (r as WikiUploadResult) : null
}

function stop(taskId: string) {
  const h = timers.value[taskId]
  if (h) {
    clearTimeout(h)
    delete timers.value[taskId]
  }
}

/** 轮询：1s 起，指数退避到 5s 上限；任务到终态即停 */
function poll(taskId: string, delay = 1000) {
  stop(taskId)
  timers.value[taskId] = window.setTimeout(async () => {
    try {
      const res: any = await getTask(taskId)
      if (res?.code) {
        // 业务错误（典型：llm-wiki 重启后内存任务表丢失）→ 落到失败态并停止轮询，避免永久「执行中」
        const i = tasks.value.findIndex((x) => x.task_id === taskId)
        if (i >= 0) tasks.value[i] = { ...tasks.value[i], status: "error", error: res.message || "任务查询失败" }
        stop(taskId)
        return
      }
      const t: WikiTask = res?.data
      if (!t) return
      const idx = tasks.value.findIndex((x) => x.task_id === taskId)
      if (idx >= 0) tasks.value[idx] = t
      if (t.status === "running") poll(taskId, Math.min(delay * 1.5, 5000))
      else stop(taskId)
    } catch {
      // 网络抖动：继续退避重试，不弹窗（避免刷屏）
      poll(taskId, Math.min(delay * 1.5, 5000))
    }
  }, delay)
}

function track(task: WikiTask) {
  if (!task?.task_id) return
  const idx = tasks.value.findIndex((x) => x.task_id === task.task_id)
  if (idx >= 0) tasks.value[idx] = task
  else tasks.value.unshift(task)
  poll(task.task_id)
}

onUnmounted(() => Object.keys(timers.value).forEach(stop))
defineExpose({ track })
</script>

<style scoped>
.tp-item { padding: 12px 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.tp-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.tp-kind { font-weight: 600; }
.tp-space, .tp-time { color: var(--el-text-color-secondary); font-size: 12px; }
.tp-running { display: flex; flex-direction: column; gap: 6px; }
.tp-hint { color: var(--el-text-color-secondary); font-size: 12px; }
.tp-retry { margin-top: 8px; }
.tp-collapse { margin-top: 8px; }
.tp-line { font-family: monospace; font-size: 12px; word-break: break-all; }
</style>
