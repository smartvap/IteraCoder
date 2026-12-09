<template>
  <el-select
    :model-value="modelValue"
    :placeholder="placeholder || '请选择数据源'"
    :style="style"
    filterable
    clearable
    :loading="loading"
    @update:model-value="onSelect"
  >
    <el-option
      v-for="ds in options"
      :key="ds.dsId"
      :label="`${ds.dsName}（${ds.dsId}）`"
      :value="ds.dsId"
    >
      <span>{{ ds.dsName }}</span>
      <span class="ds-picker-meta">{{ ds.dsId }} · {{ ds.dbType }} · {{ stateLabel(ds.manageState) }}</span>
    </el-option>
  </el-select>
</template>

<script setup lang="ts">
import { ref, onMounted, watch } from "vue"
import { pageDatasources, type DsConfig } from "@/api/DatasourceApi"
import { stateLabel } from "@/utils/dsRules"

const props = defineProps<{
  modelValue?: string
  placeholder?: string
  onlyActive?: boolean
  style?: string
}>()
const emit = defineEmits<{
  (e: "update:modelValue", v: string): void
  (e: "change", ds: DsConfig | null): void
}>()

const loading = ref(false)
const options = ref<DsConfig[]>([])

async function fetchList() {
  loading.value = true
  try {
    const res: any = await pageDatasources({ page: 1, pageSize: 200 })
    const rows: DsConfig[] = res?.data?.records || []
    options.value = rows
      .filter((d) => (d.manageState ?? "").toUpperCase() !== "DELETED")
      .filter((d) => !props.onlyActive || (d.manageState ?? "").toUpperCase() === "ACTIVE")
  } catch (e: any) {
    console.warn("[dataQa] 数据源列表加载失败:", e?.message)
    options.value = []
  } finally {
    loading.value = false
  }
}

function onSelect(v: string) {
  emit("update:modelValue", v || "")
  emit("change", options.value.find((d) => d.dsId === v) || null)
}

watch(() => props.onlyActive, () => fetchList())
onMounted(fetchList)
defineExpose({ refresh: fetchList })
</script>

<style scoped>
.ds-picker-meta { float: right; color: var(--el-text-color-secondary); font-size: 12px; margin-left: 12px; }
</style>
