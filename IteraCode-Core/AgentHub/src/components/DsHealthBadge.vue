<template>
  <span class="ds-health">
    <el-tooltip :content="tip" placement="top" :disabled="!tip">
      <el-tag :type="tagType" size="small" effect="plain">{{ label }}</el-tag>
    </el-tooltip>
    <el-button v-if="dsId" size="small" text type="primary" :loading="loading" @click="run">检测</el-button>
    <span v-if="time" class="ds-health-time">{{ fmt(time) }}</span>
  </span>
</template>

<script setup lang="ts">
import { ref, computed } from "vue"
import { ElMessage } from "element-plus"
import { healthCheck, type HealthCheckResult } from "@/api/DatasourceApi"

const props = defineProps<{ dsId?: string; state?: string; time?: string }>()
const emit = defineEmits<{ (e: "checked", r: HealthCheckResult): void }>()

const loading = ref(false)
const last = ref<HealthCheckResult | null>(null)

const effectiveState = computed(() => (last.value?.checkResult || props.state || "").toUpperCase())

const label = computed(() => {
  switch (effectiveState.value) {
    case "PASS": return "健康"
    case "FAIL": return "异常"
    case "WARN": return "告警"
    default: return "未检测"
  }
})

const tagType = computed(() => {
  switch (effectiveState.value) {
    case "PASS": return "success"
    case "FAIL": return "danger"
    case "WARN": return "warning"
    default: return "info"
  }
})

const tip = computed(() => {
  const r = last.value
  if (!r) return ""
  const parts: string[] = []
  if (r.failureCategoryText) parts.push(r.failureCategoryText)
  if (r.errorMessage) parts.push(r.errorMessage)
  if (r.failureSuggestion) parts.push(`建议：${r.failureSuggestion}`)
  if (r.failureItems?.length) parts.push(`未通过项：${r.failureItems.join("、")}`)
  if (r.costMs != null) parts.push(`耗时 ${r.costMs}ms`)
  return parts.join("；")
})

function fmt(s: string) {
  const d = new Date(s)
  return isNaN(d.getTime()) ? s : d.toLocaleString("zh-CN")
}

async function run() {
  if (!props.dsId) return
  loading.value = true
  try {
    const res: any = await healthCheck(props.dsId)
    if (res?.code) {
      ElMessage.error(res.message || "健康检查失败")
      return
    }
    last.value = res?.data || null
    if (last.value) emit("checked", last.value)
    if ((last.value?.checkResult || "").toUpperCase() === "PASS") ElMessage.success("健康检查通过")
    else ElMessage.warning("健康检查未通过，见徽标提示")
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "健康检查失败")
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.ds-health { display: inline-flex; align-items: center; gap: 6px; }
.ds-health-time { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
