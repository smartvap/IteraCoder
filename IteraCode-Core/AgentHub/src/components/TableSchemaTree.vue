<template>
  <div class="tst-wrap">
    <div class="tst-bar">
      <el-input v-model="keyword" size="small" placeholder="过滤表名" clearable style="width:200px" />
      <el-button size="small" @click="reload(true)" :loading="loading">刷新</el-button>
      <span class="tst-count">已选 {{ selected.length }} 张</span>
      <el-button size="small" text @click="clearAll" :disabled="selected.length === 0">清空</el-button>
    </div>

    <el-alert v-if="hint" class="tst-hint" type="warning" :closable="false" :title="hint" />

    <el-tree
      v-if="tables.length > 0"
      ref="treeRef"
      :data="treeData"
      show-checkbox
      check-strictly
      node-key="name"
      :props="{ label: 'label', children: 'children' }"
      :filter-node-method="filterNode"
      :default-checked-keys="selected"
      @check="onCheck"
    />
    <el-empty v-else-if="!loading" description="未读取到表结构" />
    <div v-if="loading" class="tst-loading">加载中…</div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, nextTick } from "vue"
import { ElMessage } from "element-plus"
import service from "@/http"

interface SchemaColumn { name: string; type?: string; comment?: string; isPrimaryKey?: boolean }
interface SchemaTable { name: string; comment?: string; columns?: SchemaColumn[] }

const props = defineProps<{ dsId?: string | number; modelValue?: string[] }>()
const emit = defineEmits<{ (e: "update:modelValue", v: string[]): void }>()

const loading = ref(false)
const keyword = ref("")
const tables = ref<SchemaTable[]>([])
const hint = ref("")
const treeRef = ref()
const selected = ref<string[]>(props.modelValue ? [...props.modelValue] : [])

const treeData = computed(() =>
  tables.value.map((t) => ({
    name: t.name,
    label: t.comment ? `${t.name}（${t.comment}）` : t.name,
    children: (t.columns || []).map((c) => ({
      name: `${t.name}.${c.name}`,
      label: `${c.name} ${c.type || ""}${c.isPrimaryKey ? " PK" : ""} ${c.comment || ""}`.trim(),
      disabled: true,
    })),
  })),
)

function filterNode(value: string, data: any) {
  if (!value) return true
  return String(data.label || "").toLowerCase().includes(value.toLowerCase())
}
watch(keyword, (v) => treeRef.value?.filter(v))

function onCheck() {
  // 列节点 disabled 不可点；只保留真正的表名（表名可能含点号，不能用 substring 判断）
  const checked: string[] = treeRef.value?.getCheckedKeys() || []
  const names = new Set(tables.value.map((t) => t.name))
  selected.value = checked.filter((k) => names.has(k))
  emit("update:modelValue", selected.value)
}

function clearAll() {
  treeRef.value?.setCheckedKeys([])
  selected.value = []
  emit("update:modelValue", [])
}

async function load(force = false) {
  if (!props.dsId) {
    tables.value = []
    hint.value = "未选择数据源"
    return
  }
  loading.value = true
  hint.value = ""
  try {
    const res: any = await service.get(`/sqlchat/datasources/${props.dsId}/schema`, {
      params: force ? { refresh: true } : {},
    })
    if (res?.code) {
      tables.value = []
      const msg = res.message || "读取表结构失败"
      hint.value = msg
      ElMessage.error(msg)
      return
    }
    const d = res?.data
    tables.value = d?.tables || []
    if (tables.value.length === 0) {
      hint.value =
        "该数据源下未读取到表结构。注意：本接口使用 sqlchat 自有数据源的自增 id，" +
        "与注册表的 ds_id 不是同一 id 空间；若刚在注册表新增数据源，需要先在后端建立映射。"
    }
    nextTick(() => treeRef.value?.filter(keyword.value))
  } catch (e: any) {
    tables.value = []
    const msg = e?.response?.data?.message || e?.message || "读取表结构失败"
    hint.value = msg
    ElMessage.error(msg)
  } finally {
    loading.value = false
  }
}

function reload(force = false) {
  return load(force)
}

watch(() => props.modelValue, (v) => {
  selected.value = v ? [...v] : []
  nextTick(() => treeRef.value?.setCheckedKeys(selected.value))
})
watch(() => props.dsId, () => {
  selected.value = []
  emit("update:modelValue", [])
  load()
})

onMounted(() => load(true))
defineExpose({ reload })
</script>

<style scoped>
.tst-wrap { display: flex; flex-direction: column; gap: 8px; }
.tst-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.tst-count { color: var(--el-text-color-secondary); font-size: 12px; margin-left: auto; }
.tst-hint { white-space: pre-wrap; }
.tst-loading { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
