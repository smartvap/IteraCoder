<template>
  <div class="sw-container">
    <div class="sw-header">
      <h2 class="sw-title">敏感词管理</h2>
      <el-button type="primary" @click="openAddDialog">+ 新增敏感词</el-button>
    </div>

    <!-- 搜索栏 -->
    <div class="sw-search">
      <el-input v-model="searchKeyword" placeholder="搜索敏感词..." clearable style="width:240px" @clear="fetchList" @keyup.enter="fetchList" />
      <el-select v-model="searchCategory" placeholder="分类筛选" clearable style="width:150px" @change="fetchList">
        <el-option label="通用" value="general" />
        <el-option label="政治" value="political" />
        <el-option label="色情" value="pornography" />
        <el-option label="暴力" value="violence" />
        <el-option label="自定义" value="custom" />
      </el-select>
      <el-button @click="fetchList">搜索</el-button>
      <el-button @click="handleBatchDelete" :disabled="selectedIds.length === 0" type="danger" plain>批量删除</el-button>
    </div>

    <!-- 表格 -->
    <el-table :data="tableData" border stripe v-loading="loading" @selection-change="handleSelectionChange" style="width:100%">
      <el-table-column type="selection" width="45" />
      <el-table-column prop="id" label="ID" width="60" />
      <el-table-column prop="word" label="敏感词" min-width="150" />
      <el-table-column prop="category" label="分类" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="catTag(row.category)">{{ catLabel(row.category) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="level" label="级别" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="row.level === 'block' ? 'danger' : 'warning'">{{ row.level === 'block' ? '拦截' : '警告' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="enabled" label="状态" width="70">
        <template #default="{ row }">
          <el-switch v-model="row.enabled" :active-value="1" :inactive-value="0" size="small" @change="toggleEnabled(row)" />
        </template>
      </el-table-column>
      <el-table-column prop="updateTime" label="更新时间" width="170">
        <template #default="{ row }">{{ fmtDate(row.updateTime) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{ row }">
          <el-button size="small" text type="primary" @click="openEditDialog(row)">编辑</el-button>
          <el-button size="small" text type="danger" @click="handleDelete(row.id)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 分页 -->
    <div class="sw-pagination">
      <el-pagination
        v-model:current-page="pageNum" v-model:page-size="pageSize"
        :total="total" :page-sizes="[10, 20, 50, 100]"
        layout="total, sizes, prev, pager, next"
        @change="fetchList"
      />
    </div>

    <!-- 新增/编辑弹窗 -->
    <el-dialog v-model="dialogVisible" :title="isEdit ? '编辑敏感词' : '新增敏感词'" width="480px">
      <el-form :model="form" label-width="70px">
        <el-form-item label="敏感词" required>
          <el-input v-model="form.word" placeholder="输入敏感词" />
        </el-form-item>
        <el-form-item label="分类">
          <el-select v-model="form.category" style="width:100%">
            <el-option label="通用" value="general" />
            <el-option label="政治" value="political" />
            <el-option label="色情" value="pornography" />
            <el-option label="暴力" value="violence" />
            <el-option label="自定义" value="custom" />
          </el-select>
        </el-form-item>
        <el-form-item label="级别">
          <el-radio-group v-model="form.level">
            <el-radio value="block">拦截（阻止发送）</el-radio>
            <el-radio value="warn">警告（提示但放行）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="handleSave">{{ isEdit ? '保存' : '添加' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from "vue"
import { ElMessage, ElMessageBox } from "element-plus"
import {
  getSensitiveWordList, addSensitiveWord, updateSensitiveWord,
  deleteSensitiveWord, batchDeleteSensitiveWords,
  type SensitiveWord,
} from "@/api/SensitiveWordApi"

const loading = ref(false)
const tableData = ref<SensitiveWord[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)
const searchKeyword = ref("")
const searchCategory = ref("")
const selectedIds = ref<number[]>([])
const dialogVisible = ref(false)
const isEdit = ref(false)
const form = ref<SensitiveWord>({ word: "", category: "general", level: "block", enabled: 1 })

function catLabel(v: string) { const m: Record<string, string> = { general: "通用", political: "政治", pornography: "色情", violence: "暴力", custom: "自定义" }; return m[v] || v }
function catTag(v: string) { const m: Record<string, string> = { general: "", political: "danger", pornography: "danger", violence: "warning", custom: "info" }; return m[v] || "" }
function fmtDate(s?: string) { if (!s) return ""; const d = new Date(s); return d.toLocaleString("zh-CN") }

async function fetchList() {
  loading.value = true
  try {
    const res = await getSensitiveWordList({ pageNum: pageNum.value, pageSize: pageSize.value, keyword: searchKeyword.value || undefined, category: searchCategory.value || undefined })
    const d = (res as any).data
    tableData.value = d?.records || []
    total.value = d?.total || 0
  } catch (e: any) { ElMessage.error("加载失败") }
  finally { loading.value = false }
}

function handleSelectionChange(rows: SensitiveWord[]) {
  selectedIds.value = rows.map(r => r.id!).filter(Boolean) as number[]
}

function openAddDialog() {
  isEdit.value = false; form.value = { word: "", category: "general", level: "block", enabled: 1 }; dialogVisible.value = true
}
function openEditDialog(row: SensitiveWord) {
  isEdit.value = true; form.value = { ...row }; dialogVisible.value = true
}

async function handleSave() {
  if (!form.value.word.trim()) { ElMessage.warning("请输入敏感词"); return }
  try {
    if (isEdit.value) { await updateSensitiveWord(form.value); ElMessage.success("修改成功") }
    else { await addSensitiveWord(form.value); ElMessage.success("添加成功") }
    dialogVisible.value = false; fetchList()
  } catch (e: any) { ElMessage.error("操作失败") }
}

async function handleDelete(id?: number) {
  if (!id) return
  try { await ElMessageBox.confirm("确认删除？", "提示", { type: "warning" }) } catch { return }
  try { await deleteSensitiveWord(id); ElMessage.success("删除成功"); fetchList() } catch (e: any) { ElMessage.error("删除失败") }
}

async function handleBatchDelete() {
  try { await ElMessageBox.confirm(`确认删除 ${selectedIds.value.length} 条？`, "提示", { type: "warning" }) } catch { return }
  try { await batchDeleteSensitiveWords(selectedIds.value); ElMessage.success("删除成功"); fetchList() } catch (e: any) { ElMessage.error("删除失败") }
}

async function toggleEnabled(row: SensitiveWord) {
  try { await updateSensitiveWord({ id: row.id, word: row.word, category: row.category, level: row.level, enabled: row.enabled }) } catch { fetchList() }
}

onMounted(() => fetchList())
</script>

<style scoped>
.sw-container { padding: 20px; max-width: 1200px; margin: 0 auto; }
.sw-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.sw-title { margin: 0; font-size: 18px; font-weight: 600; }
.sw-search { display: flex; gap: 10px; margin-bottom: 16px; flex-wrap: wrap; }
.sw-pagination { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
