<template>
  <div class="we-wrap">
    <el-form-item label="白名单模式">
      <el-radio-group v-model="mode" @change="emitValue">
        <el-radio value="ALL">全部放行</el-radio>
        <el-radio value="DENY_ONLY">仅禁止下列表</el-radio>
        <el-radio value="ALLOW_ONLY">仅允许下列表</el-radio>
        <el-radio value="">未配置（全部可访问）</el-radio>
      </el-radio-group>
    </el-form-item>

    <el-form-item v-if="mode && mode !== 'ALL'" label="表名规则">
      <div class="we-tables">
        <el-tag v-for="(t, i) in tables" :key="t + i" closable size="small" @close="removeTable(i)">
          {{ t }}
        </el-tag>
        <el-input
          v-model="newTable"
          size="small"
          style="width:200px"
          placeholder="输入表名后回车，支持 * 或 %"
          @keyup.enter="addTable"
        />
        <el-select
          v-if="availableTables && availableTables.length > 0"
          v-model="picked"
          size="small"
          placeholder="从表结构选"
          filterable
          clearable
          style="width:200px"
          @change="onPick"
        >
          <el-option v-for="t in availableTables" :key="t" :label="t" :value="t" />
        </el-select>
      </div>
    </el-form-item>

    <el-alert
      v-if="mode === 'ALLOW_ONLY' && tables.length === 0"
      class="we-alert"
      type="error"
      :closable="false"
      title="已选「仅允许下列表」但清单为空 —— 这是「拒绝全部表」的 fail-closed 语义，后端会拦截启用（BR-001）。请填写表名或切换模式。"
    />
    <el-alert
      v-else-if="mode === 'DENY_ONLY' && tables.length === 0"
      class="we-alert"
      type="info"
      :closable="false"
      title="黑名单为空 = 全部表放行"
    />
    <el-alert
      v-else-if="mode === 'ALL'"
      class="we-alert"
      type="warning"
      :closable="false"
      title="全部放行：忽略表清单，安全由只读账号 + 敏感字段策略 + 行数/时长限制兜底"
    />

    <el-form-item v-if="mode === 'ALLOW_ONLY'" label="列级限制（可选）">
      <div class="we-cols">
        <div v-for="t in tables" :key="t" class="we-col-row">
          <span class="we-col-table">{{ t }}</span>
          <el-input
            :model-value="(columns[t] || []).join(',')"
            size="small"
            style="width:320px"
            :disabled="isWildcard(t)"
            placeholder="留空=整表放行；填写=仅这些列可用，逗号分隔"
            @update:model-value="(v: string) => setColumns(t, v)"
          />
          <el-tag v-if="isWildcard(t)" size="small" type="info">通配表不支持列级限制</el-tag>
        </div>
        <div v-if="tables.length === 0" class="we-empty">先填写表名</div>
      </div>
    </el-form-item>

    <div v-if="mode" class="we-preview">
      <span class="we-preview-label">语义：</span>
      <span>{{ previewText }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from "vue"
import { isExplicitRejectAll, whitelistModeLabel, type WhitelistRule } from "@/utils/dsRules"

const props = defineProps<{ modelValue?: WhitelistRule | null; availableTables?: string[] }>()
const emit = defineEmits<{ (e: "update:modelValue", v: WhitelistRule | null): void }>()

const mode = ref<string>((props.modelValue?.mode ?? "") as string)
const tables = ref<string[]>(props.modelValue?.tables ? [...props.modelValue.tables] : [])
const columns = ref<Record<string, string[]>>({ ...(props.modelValue?.columns || {}) })
const newTable = ref("")
const picked = ref("")

const isWildcard = (t: string) => t.includes("*") || t.includes("%")

const previewText = computed(() => {
  const label = whitelistModeLabel(mode.value)
  if (mode.value === "ALL") return `${label}（忽略表清单）`
  const list = tables.value.length > 0 ? `（${tables.value.join("、")}）` : "（清单为空）"
  if (mode.value === "ALLOW_ONLY" && tables.value.length === 0) return `${label}${list} → 拒绝全部表`
  if (mode.value === "DENY_ONLY" && tables.value.length === 0) return `${label}${list} → 全部表放行`
  return `${label}${list}`
})

function addTable() {
  const t = newTable.value.trim()
  if (!t) return
  if (!tables.value.includes(t)) tables.value.push(t)
  newTable.value = ""
  emitValue()
}

function removeTable(i: number) {
  const t = tables.value[i]
  tables.value.splice(i, 1)
  if (t) delete columns.value[t]
  emitValue()
}

function onPick(t: string) {
  if (t && !tables.value.includes(t)) tables.value.push(t)
  picked.value = ""
  emitValue()
}

function setColumns(table: string, raw: string) {
  const list = raw.split(",").map((s) => s.trim()).filter(Boolean)
  if (list.length === 0) delete columns.value[table]
  else columns.value[table] = list
  emitValue()
}

function emitValue() {
  // 未配置模式 = 不提交 whitelist（后端 null 语义是「全部可访问」）
  if (!mode.value) {
    emit("update:modelValue", null)
    return
  }
  const w: WhitelistRule = { mode: mode.value, tables: [...tables.value] }
  if (mode.value === "ALLOW_ONLY") {
    const cols: Record<string, string[]> = {}
    for (const [k, v] of Object.entries(columns.value)) {
      if (tables.value.includes(k) && !isWildcard(k) && v.length > 0) cols[k] = v
    }
    if (Object.keys(cols).length > 0) w.columns = cols
  }
  emit("update:modelValue", w)
}

watch(() => props.modelValue, (v) => {
  mode.value = (v?.mode ?? "") as string
  tables.value = v?.tables ? [...v.tables] : []
  columns.value = { ...(v?.columns || {}) }
}, { deep: true })

defineExpose({
  isExplicitRejectAll: () => isExplicitRejectAll({ mode: mode.value, tables: tables.value }),
})
</script>

<style scoped>
.we-tables { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.we-alert { margin-bottom: 12px; }
.we-cols { display: flex; flex-direction: column; gap: 6px; width: 100%; }
.we-col-row { display: flex; align-items: center; gap: 8px; }
.we-col-table { min-width: 160px; font-family: monospace; }
.we-empty { color: var(--el-text-color-secondary); font-size: 12px; }
.we-preview { color: var(--el-text-color-secondary); font-size: 12px; }
.we-preview-label { font-weight: 600; }
</style>
