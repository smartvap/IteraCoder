<template>
  <div class="kb-page">
    <div class="kb-head">
      <h2 class="kb-title">知识库维护</h2>
      <div class="kb-head-right">
        <input
          ref="fileInputRef"
          type="file"
          class="kb-file-hidden"
          accept=".md,.markdown,.txt,.docx,.pdf,.pptx,.xlsx"
          @change="onFilePicked"
        />
        <el-button size="small" :disabled="!currentSpace" :loading="uploading" @click="pickFile">导入文档</el-button>
        <el-button size="small" :disabled="!currentSpace" @click="doSync">增量同步</el-button>
        <el-button size="small" text @click="taskDrawer = true">任务</el-button>
        <el-tag v-if="healthLoaded" size="small" :type="healthOk ? 'success' : 'danger'" effect="plain">
          {{ healthOk ? "知识库可用" : "知识库异常" }}
        </el-tag>
        <el-button size="small" @click="loadHealth" :loading="healthLoading">刷新状态</el-button>
      </div>
    </div>

    <el-alert
      v-if="healthLoaded && !healthOk"
      class="kb-alert"
      type="error"
      :closable="false"
      :title="healthHint"
    />

    <div class="kb-body">
      <!-- 左：空间 + 页目录 -->
      <div class="kb-left">
        <div class="kb-left-head">
          <span>空间</span>
          <el-button size="small" text type="primary" @click="openSpaceDialog">新建</el-button>
        </div>
        <el-input v-model="spaceKeyword" size="small" placeholder="过滤空间" clearable />
        <el-scrollbar class="kb-scroll">
          <div
            v-for="s in filteredSpaces"
            :key="s.name"
            class="kb-space"
            :class="{ active: s.name === currentSpace }"
            @click="selectSpace(s.name)"
          >
            <span class="kb-space-name">{{ s.name }}</span>
            <span class="kb-space-count">{{ s.page_count ?? 0 }}</span>
            <el-button size="small" text type="danger" @click.stop="removeSpace(s.name)">删</el-button>
          </div>
          <el-empty v-if="filteredSpaces.length === 0" description="暂无空间" :image-size="60" />
        </el-scrollbar>

        <el-divider class="kb-divider" />

        <div class="kb-left-head">
          <span>知识页</span>
          <span class="kb-left-hint">{{ currentSpace || "未选空间" }}</span>
        </div>
        <el-input
          v-model="pageKeyword"
          size="small"
          placeholder="过滤页路径"
          clearable
          :disabled="!currentSpace"
        />
        <el-scrollbar class="kb-scroll">
          <el-tree
            v-if="pageTree.length > 0"
            ref="pageTreeRef"
            :data="pageTree"
            node-key="path"
            :props="{ label: 'label', children: 'children' }"
            :filter-node-method="filterPageNode"
            highlight-current
            @node-click="onPageClick"
          />
          <el-empty
            v-else
            :description="currentSpace ? '暂无知识页' : '请先选择空间'"
            :image-size="60"
          />
        </el-scrollbar>
      </div>

      <!-- 中：编辑区 -->
      <div class="kb-mid">
        <div class="kb-mid-bar">
          <el-button size="small" type="primary" :disabled="!currentSpace" @click="createPageDialog">
            新建页
          </el-button>
          <el-button size="small" :disabled="!currentPath" :loading="saving" @click="savePage">保存</el-button>
          <el-button size="small" type="danger" plain :disabled="!currentPath" @click="removePage">删除</el-button>
          <el-radio-group v-model="editMode" size="small" class="kb-mode">
            <el-radio-button value="edit">编辑</el-radio-button>
            <el-radio-button value="preview">预览</el-radio-button>
          </el-radio-group>
        </div>

        <div v-if="currentPath" class="kb-meta">
          <span class="kb-meta-path">{{ currentPath }}</span>
          <el-tag size="small" type="info">{{ pageDetail?.type || "doc" }}</el-tag>
          <el-tag v-for="t in pageDetail?.tags || []" :key="t" size="small" effect="plain">{{ t }}</el-tag>
          <span class="kb-meta-text">分块 {{ pageDetail?.chunk_count ?? 0 }}</span>
          <span class="kb-meta-text">{{ pageDetail?.updated_at || "" }}</span>
        </div>

        <el-input
          v-if="currentPath && editMode === 'edit'"
          v-model="content"
          type="textarea"
          :autosize="{ minRows: 16 }"
          class="kb-editor"
          placeholder="markdown 正文（可含 frontmatter）"
          @input="dirty = true"
        />
        <div v-else-if="currentPath" class="kb-preview" v-html="renderedHtml" />
        <el-empty v-else description="从左侧选择一个知识页，或点「新建页」" />
      </div>

      <div class="kb-right">
        <KnowledgeSearchPanel :space="currentSpace" @open="openPage" />
      </div>
    </div>

    <TaskProgressDrawer ref="taskDrawerRef" v-model="taskDrawer" :space="currentSpace" @retry="retryUpload" />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, nextTick } from "vue"
import { ElMessage, ElMessageBox } from "element-plus"
import { useRoute } from "vue-router"
import { marked } from "marked"
import DOMPurify from "dompurify"
import {
  listSpaces, createSpace, deleteSpace, listPages, wikiHealth,
  getPage, createPage, updatePage, deletePage,
  type WikiSpace, type WikiPageBrief, type WikiPage,
} from "@/api/KnowledgeApi"
import KnowledgeSearchPanel from "@/components/KnowledgeSearchPanel.vue"
import TaskProgressDrawer from "@/components/TaskProgressDrawer.vue"
import { uploadPage, syncPages, type WikiTask } from "@/api/KnowledgeApi"

/* ---- 健康状态 ---- */
const route = useRoute()
const health = ref<any>(null)
const healthLoading = ref(false)
const healthLoaded = ref(false)
const healthOk = computed(
  () => !!(health.value && health.value.status === "ok" && health.value.embedding_ready !== false),
)
const healthHint = computed(() => {
  const h = health.value
  if (!h) return "知识库服务不可达。请确认 llm-wiki（Python）已在 8000 端口启动。"
  const problems: string[] = []
  if (h.embedding_ready === false) problems.push("embedding 服务不可用（检查 Ollama 与 embedding 模型）")
  if (h.chroma_ready === false) problems.push("ChromaDB 不可用")
  return problems.length > 0 ? `知识库服务异常：${problems.join("；")}` : "知识库服务状态异常"
})

async function loadHealth() {
  healthLoading.value = true
  try {
    const res: any = await wikiHealth()
    health.value = res?.data || null
  } catch {
    health.value = null
  } finally {
    healthLoaded.value = true
    healthLoading.value = false
  }
}

/* ---- 空间 ---- */
const spaces = ref<WikiSpace[]>([])
const currentSpace = ref("")
const spaceKeyword = ref("")
const filteredSpaces = computed(() =>
  spaceKeyword.value
    ? spaces.value.filter((s) => s.name.toLowerCase().includes(spaceKeyword.value.toLowerCase()))
    : spaces.value,
)

async function loadSpaces() {
  try {
    const res: any = await listSpaces()
    spaces.value = res?.data || []
    if (!currentSpace.value && spaces.value.length > 0) selectSpace(spaces.value[0].name)
  } catch (e: any) {
    spaces.value = []
    ElMessage.error(e?.response?.data?.message || "加载空间失败")
  }
}

async function selectSpace(name: string) {
  if (name === currentSpace.value) return
  if (!(await confirmDiscard())) return
  currentSpace.value = name
  currentPath.value = ""
  pageDetail.value = null
  content.value = ""
  dirty.value = false
  loadPages()
}

async function openSpaceDialog() {
  try {
    const { value } = await ElMessageBox.prompt(
      "空间名仅允许 2-62 位字母/数字/._-，且首字符为字母或数字（不能含中文）",
      "新建知识空间",
      {
        inputPattern: /^[a-zA-Z0-9][a-zA-Z0-9._-]{1,61}$/,
        inputErrorMessage: "格式非法：需 2-62 位字母/数字/._-，首字符须为字母或数字",
        confirmButtonText: "创建",
        cancelButtonText: "取消",
      },
    )
    const res: any = await createSpace({ name: value, types: ["table", "index", "doc"] })
    if (res?.code) {
      ElMessage.error(res.message || "创建失败")
      return
    }
    ElMessage.success("空间已创建")
    await loadSpaces()
  } catch (e: any) {
    if (e === "cancel" || e === "close") return
    ElMessage.error(e?.response?.data?.message || e?.message || "创建失败")
  }
}

async function removeSpace(name: string) {
  try {
    await ElMessageBox.confirm(
      `将删除空间「${name}」及其全部知识页与向量，且不可恢复。确认删除？`,
      "危险操作",
      { type: "warning", confirmButtonText: "确认删除", cancelButtonText: "取消" },
    )
  } catch { return }
  try {
    const res: any = await deleteSpace(name)
    if (res?.code) {
      ElMessage.error(res.message || "删除失败")
      return
    }
    ElMessage.success("已删除")
    if (currentSpace.value === name) currentSpace.value = ""
    await loadSpaces()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "删除失败")
  }
}

/* ---- 页目录 ---- */
const pages = ref<WikiPageBrief[]>([])
const currentPath = ref("")
const pageKeyword = ref("")
const pageTreeRef = ref()

interface TreeNode { path: string; label: string; isPage?: boolean; children?: TreeNode[] }

/** 把扁平 path 列表拼成目录树（path 形如 参数库/AR_INV_PARAMDETAIL.md） */
function buildTree(list: WikiPageBrief[]): TreeNode[] {
  const root: TreeNode[] = []
  for (const p of list) {
    const segs = (p.path || "").split("/").filter(Boolean)
    if (segs.length === 0) continue
    let level = root
    let acc = ""
    segs.forEach((seg, i) => {
      acc = acc ? `${acc}/${seg}` : seg
      const isLeaf = i === segs.length - 1
      let node = level.find((n) => n.label === seg)
      if (!node) {
        node = { path: acc, label: seg, children: [] }
        level.push(node)
      }
      if (isLeaf) {
        node.path = p.path
        node.isPage = true
      }
      level = node.children as TreeNode[]
    })
  }
  // 去掉空 children，避免 el-tree 渲染出假箭头
  const prune = (nodes: TreeNode[]) => {
    nodes.forEach((n) => {
      if (n.children && n.children.length === 0) delete n.children
      else if (n.children) prune(n.children)
    })
    return nodes
  }
  return prune(root)
}

const pageTree = computed(() => buildTree(pages.value))

function filterPageNode(value: string, data: any) {
  if (!value) return true
  return String(data.path || "").toLowerCase().includes(value.toLowerCase())
}
watch(pageKeyword, (v) => pageTreeRef.value?.filter(v))

async function loadPages() {
  if (!currentSpace.value) {
    pages.value = []
    return
  }
  try {
    const res: any = await listPages(currentSpace.value)
    pages.value = res?.data || []
    nextTick(() => pageTreeRef.value?.filter(pageKeyword.value))
  } catch (e: any) {
    pages.value = []
    ElMessage.error(e?.response?.data?.message || "加载知识页失败")
  }
}

function onPageClick(data: any) {
  // 以 isPage 判定（Task 10 的 TreeNode.isPage），不能用 !children：
  // 同一路径既是页又是目录时该节点同时带 children 与 isPage，仍必须可选
  if (data?.isPage) openPage(data.path)
}

/* ---- 页编辑 ---- */
const pageDetail = ref<WikiPage | null>(null)
const content = ref("")
const editMode = ref<"edit" | "preview">("edit")
const saving = ref(false)
const dirty = ref(false)

const renderedHtml = computed(() =>
  DOMPurify.sanitize(marked.parse(content.value || "", { async: false }) as string),
)

async function confirmDiscard(): Promise<boolean> {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm("当前页有未保存修改，确定切换？", "提示", { type: "warning" })
    return true
  } catch {
    return false
  }
}

async function openPage(path: string) {
  if (!(await confirmDiscard())) return
  try {
    const res: any = await getPage(currentSpace.value, path)
    if (res?.code) {
      ElMessage.error(res.message || "打开知识页失败")
      return
    }
    pageDetail.value = res?.data || null
    content.value = pageDetail.value?.content || ""
    currentPath.value = path
    dirty.value = false
    editMode.value = "edit"
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "打开知识页失败")
  }
}

async function createPageDialog() {
  if (!currentSpace.value) return
  try {
    const { value } = await ElMessageBox.prompt(
      "页面相对路径，可含子目录，例如 参数库/NEW_TABLE.md",
      `在 ${currentSpace.value} 新建知识页`,
      {
        inputPattern: /^\S.*\.(md|markdown)$/,
        inputErrorMessage: "需为 .md / .markdown 结尾的相对路径",
        confirmButtonText: "创建",
        cancelButtonText: "取消",
      },
    )
    const res: any = await createPage(currentSpace.value, { path: value, content: `# ${value}\n\n` })
    if (res?.code) {
      const msg = res.message || "创建失败"
      ElMessage.error(msg.includes("已存在") ? "页面已存在，请换个路径" : msg)
      return
    }
    ElMessage.success("已创建")
    await loadPages()
    await openPage(value)
  } catch (e: any) {
    if (e === "cancel" || e === "close") return
    const msg = e?.response?.data?.message || e?.message || "创建失败"
    ElMessage.error(msg.includes("已存在") ? "页面已存在，请换个路径" : msg)
  }
}

async function savePage() {
  if (!currentPath.value) return
  saving.value = true
  try {
    const res: any = await updatePage(currentSpace.value, currentPath.value, {
      path: currentPath.value,
      content: content.value,
    })
    if (res?.code) {
      ElMessage.error(res.message || "保存失败")
      return
    }
    dirty.value = false
    ElMessage.success("已保存并重新索引")
    await openPage(currentPath.value)
    await loadPages()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "保存失败")
  } finally {
    saving.value = false
  }
}

async function removePage() {
  if (!currentPath.value) return
  try {
    await ElMessageBox.confirm(`确认删除「${currentPath.value}」？`, "提示", { type: "warning" })
  } catch { return }
  try {
    const res: any = await deletePage(currentSpace.value, currentPath.value)
    if (res?.code) {
      ElMessage.error(res.message || "删除失败")
      return
    }
    ElMessage.success("已删除")
    currentPath.value = ""
    pageDetail.value = null
    content.value = ""
    dirty.value = false
    await loadPages()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "删除失败")
  }
}

/* ---- 导入 / 同步 ---- */
const taskDrawer = ref(false)
const taskDrawerRef = ref()
const fileInputRef = ref<HTMLInputElement>()
const uploading = ref(false)
const lastUploadFile = ref<File | null>(null)
const lastUploadSubdir = ref("")
const lastUploadTaskId = ref("")

const SUPPORTED = [".md", ".markdown", ".txt", ".docx", ".pdf", ".pptx", ".xlsx"]

/** 预测后端入库后的页路径：md/markdown 保原名，其余格式统一转 .md
 *  （对齐 llm-wiki app/services/page_service.py:172-186 的 target_name；subdir 恒为 ""，故无目录前缀） */
function expectedPageName(name: string): string {
  const dot = name.lastIndexOf(".")
  const ext = dot >= 0 ? name.slice(dot).toLowerCase() : ""
  if (ext === ".md" || ext === ".markdown") return name
  return `${dot >= 0 ? name.slice(0, dot) : name}.md`
}

function pickFile() {
  if (!currentSpace.value) return
  fileInputRef.value?.click()
}

async function onFilePicked(ev: Event) {
  const input = ev.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = "" // 允许连续选同一个文件
  if (!file) return
  const dot = file.name.lastIndexOf(".")
  const ext = dot >= 0 ? file.name.slice(dot).toLowerCase() : ""
  if (!SUPPORTED.includes(ext)) {
    ElMessage.error(`不支持的格式：${ext || "(无扩展名)"}（支持 ${SUPPORTED.join(", ")}）`)
    return
  }
  uploading.value = true
  try {
    // 先做存在性预检：已存在就让用户决定是否覆盖，避免任务白跑一趟 error
    const exists = pages.value.some((p) => p.path === expectedPageName(file.name))
    let overwrite = false
    if (exists) {
      try {
        await ElMessageBox.confirm(
          `页面「${expectedPageName(file.name)}」已存在，是否覆盖？`,
          "覆盖确认",
          { type: "warning", confirmButtonText: "覆盖", cancelButtonText: "取消" },
        )
        overwrite = true
      } catch {
        uploading.value = false
        return
      }
    }
    const res: any = await uploadPage(currentSpace.value, file, { overwrite })
    if (res?.code) {
      ElMessage.error(res.message || "导入失败")
      return
    }
    lastUploadFile.value = file
    lastUploadSubdir.value = ""
    lastUploadTaskId.value = (res?.data as WikiTask)?.task_id || ""
    taskDrawer.value = true
    taskDrawerRef.value?.track(res?.data as WikiTask)
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "导入失败")
  } finally {
    uploading.value = false
  }
}

async function doSync() {
  if (!currentSpace.value) return
  try {
    const res: any = await syncPages(currentSpace.value)
    if (res?.code) {
      ElMessage.error(res.message || "同步失败")
      return
    }
    taskDrawer.value = true
    taskDrawerRef.value?.track(res?.data as WikiTask)
    // 同步会增删页，稍等片刻刷新目录树
    window.setTimeout(() => loadPages(), 3000)
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "同步失败")
  }
}

/** 任务失败后的覆盖重试（仅 upload 类型、且仍持有该任务对应文件时可用） */
async function retryUpload(t: WikiTask) {
  if (t.kind !== "upload" || !lastUploadFile.value || t.task_id !== lastUploadTaskId.value) {
    ElMessage.info("该任务无法自动重试，请重新发起")
    return
  }
  try {
    const res: any = await uploadPage(t.space || currentSpace.value, lastUploadFile.value, {
      overwrite: true,
      subdir: lastUploadSubdir.value,
    })
    if (res?.code) {
      ElMessage.error(res.message || "重试失败")
      return
    }
    taskDrawerRef.value?.track(res?.data as WikiTask)
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "重试失败")
  }
}

onMounted(async () => {
  // 支持 /data-qa/knowledge?space=xxx&path=yyy 直达。
  // 先落 currentSpace，loadSpaces() 就不会再默认选中第一个空间（避免多打一次 pages）。
  const qs = route.query
  const qSpace = typeof qs.space === "string" ? qs.space : ""
  const qPath = typeof qs.path === "string" ? qs.path : ""
  if (qSpace) currentSpace.value = qSpace
  await loadHealth()
  await loadSpaces()
  if (qSpace) {
    await loadPages()
    if (qPath) await openPage(qPath)
  }
  await nextTick()
})
</script>

<style scoped>
.kb-page { padding: 16px; display: flex; flex-direction: column; height: 100%; }
.kb-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; }
.kb-title { margin: 0; font-size: 18px; font-weight: 600; }
.kb-head-right { display: flex; align-items: center; gap: 8px; }
.kb-alert { margin-bottom: 12px; }
.kb-body { display: flex; gap: 12px; flex: 1; min-height: 0; }
.kb-left { width: 300px; display: flex; flex-direction: column; gap: 6px; border-right: 1px solid var(--el-border-color-lighter); padding-right: 12px; }
.kb-left-head { display: flex; align-items: center; justify-content: space-between; font-weight: 600; font-size: 13px; }
.kb-left-hint { font-weight: 400; color: var(--el-text-color-secondary); font-size: 12px; }
.kb-scroll { flex: 1; min-height: 0; }
.kb-space { display: flex; align-items: center; gap: 6px; padding: 4px 6px; border-radius: 4px; cursor: pointer; }
.kb-space:hover { background: var(--el-fill-color-light); }
.kb-space.active { background: var(--el-color-primary-light-9); }
.kb-space-name { flex: 1; font-size: 13px; }
.kb-space-count { color: var(--el-text-color-secondary); font-size: 12px; }
.kb-divider { margin: 8px 0; }
.kb-mid { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.kb-mid-bar { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.kb-mode { margin-left: auto; }
.kb-meta { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.kb-meta-path { font-family: monospace; font-size: 12px; }
.kb-meta-text { color: var(--el-text-color-secondary); font-size: 12px; }
.kb-editor { flex: 1; }
.kb-preview { flex: 1; overflow: auto; border: 1px solid var(--el-border-color-lighter); border-radius: 4px; padding: 12px; }
.kb-right { width: 340px; border-left: 1px solid var(--el-border-color-lighter); padding-left: 12px; display: flex; flex-direction: column; }
.kb-file-hidden { display: none; }
</style>
