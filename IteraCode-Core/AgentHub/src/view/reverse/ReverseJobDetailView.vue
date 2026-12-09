<template>
  <div class="rv-page" v-loading="loading">
    <!-- 顶栏 -->
    <div class="rv-toolbar">
      <div class="rv-toolbar-left">
        <el-button size="small" text @click="goBack">
          <el-icon><ArrowLeft /></el-icon>
        </el-button>
        <h2 class="rv-title">{{ job?.name || "作业详情" }}</h2>
        <span v-if="job" class="rv-status" :class="statusClass(job.status)">{{ STATUS_TEXT[job.status] }}</span>
        <span v-if="job" class="rv-muted rv-mono">{{ job.jobNo }}</span>
        <ReceiptBadge :receipt="validateReceipt" />
      </div>
      <div class="rv-toolbar-right">
        <el-button size="small" type="primary" :disabled="job?.status !== 'DONE'" @click="goGraph">
          查看结构图
        </el-button>
        <el-button size="small" @click="goChat">向它提问</el-button>
        <el-button
          v-if="job && (job.status === 'RUNNING' || job.status === 'QUEUED')"
          size="small"
          type="warning"
          plain
          @click="handleCancel"
        >
          取消
        </el-button>
        <el-button
          v-if="job && (job.status === 'FAILED' || job.status === 'CANCELED')"
          size="small"
          plain
          @click="handleRerun"
        >
          重新执行
        </el-button>
        <el-button size="small" text @click="refreshAll">
          <el-icon><Refresh /></el-icon>
        </el-button>
      </div>
    </div>

    <div class="rv-body" v-if="job">
      <div class="detail-grid">
        <!-- 左列 -->
        <div class="detail-left">
          <div class="rv-card">
            <div class="rv-card__header">
              <span class="rv-card__title">执行进度</span>
              <span class="rv-muted">
                {{ job.progress }}%<template v-if="job.stage"> · {{ stageLabel(job.stage) }}</template>
              </span>
            </div>
            <div class="rv-card__body">
              <div class="rv-progress" style="margin-bottom: 14px">
                <div class="rv-progress__bar" :class="barClass(job.status)" :style="{ width: job.progress + '%' }" />
              </div>
              <StageTimeline
                :receipts="receipts"
                :stage="job.stage"
                :status="job.status"
                :failed-stage="failedStage"
              />
              <div v-if="job.errorMsg" class="detail-error">{{ job.errorMsg }}</div>
            </div>
          </div>

          <div class="rv-card" style="margin-top: 12px">
            <div class="rv-card__header">
              <span class="rv-card__title">运行日志</span>
              <div class="log-head-right">
                <span class="rv-muted">尾部 {{ logs.length }} 行</span>
                <el-button size="small" text @click="toggleLogAll">{{ logAll ? "收起" : "全部" }}</el-button>
              </div>
            </div>
            <div class="rv-card__body" style="padding-top: 10px">
              <pre class="rv-log" :style="{ maxHeight: logAll ? '520px' : '260px' }">{{ logs.join("\n") || "暂无日志" }}</pre>
            </div>
          </div>

          <!-- 【改造 2026-12-01】「类检索」模块改为「项目模块」：按逆向源码真实目录结构以
               el-tree 树形展示（数据来自 GET /reverse/jobs/{id}/source/tree），展开到 .java
               叶子点击 → 打开已有 SourceViewDialog 从头查看源码；顶部保留本地关键字过滤框
               （el-tree filter-node-method 纯前端过滤，不调后端，保留原类检索的搜索价值）。
               原代码（类检索模块）：
                 <div class="rv-card__header">
                   <span class="rv-card__title">类检索</span>
                   <span class="rv-muted">按类名 / 全限定名，最多 20 条</span>
                 </div>
                 <div class="rv-card__body">
                   <div class="class-search">
                     <el-input v-model="classKeyword" placeholder="例如 OrderSplitAndExeCall" ... />
                     <el-button size="small" @click="searchClasses">搜索</el-button>
                   </div>
                   <el-table :data="classes" size="small" empty-text="输入关键字后搜索" ...>
                     ...类/包/模块/方法/证据列 + 「源码」操作列（openSource）...
                   </el-table>
                 </div>
               问题：类检索表格仅展示类名/包/行号区间，用户反馈"没看到源码信息"，不直观；
               改为目录树按真实文件结构展示，叶子点击直接看源码。
               后端 /jobs/{id}/classes 检索 API 与 reverseApi.searchClasses 保留不删（其他页面仍可用），
               本页类检索表格代码随模块替换移除（不再被引用，避免死代码）。
               @author niezhuangzhuang 更新时间 2026-12-01 -->
          <div class="rv-card" style="margin-top: 12px">
            <div class="rv-card__header">
              <span class="rv-card__title">项目模块</span>
              <span class="rv-muted">点击 .java 文件查看源码</span>
            </div>
            <div class="rv-card__body">
              <div class="class-search">
                <el-input
                  v-model="treeFilter"
                  placeholder="过滤文件 / 目录名（本地过滤，如 Order）"
                  size="small"
                  clearable
                />
              </div>
              <!-- 旧作业无源码（后端 404）→ 空态提示 -->
              <div v-if="treeError" class="tree-empty">该作业无源码数据，重跑后可用</div>
              <div v-else class="tree-wrap" v-loading="treeLoading">
                <el-tree
                  ref="treeRef"
                  :key="treeFilter ? 'tree-filtered' : 'tree'"
                  :data="sourceTree ? [sourceTree] : []"
                  node-key="path"
                  :props="{ label: 'name', children: 'children', isLeaf: (d: SourceTreeNode) => !d.dir }"
                  :default-expanded-keys="defaultExpandedKeys"
                  :default-expand-all="!!treeFilter"
                  :expand-on-click-node="false"
                  :filter-node-method="filterNode"
                  @node-click="onNodeClick"
                >
                  <template #default="{ data }">
                    <span class="tree-node" :class="{ 'tree-node--java': !data.dir }">
                      <el-icon v-if="data.dir"><Folder /></el-icon>
                      <el-icon v-else><Document /></el-icon>
                      <span>{{ data.name }}</span>
                    </span>
                  </template>
                </el-tree>
              </div>
            </div>
          </div>
        </div>

        <!-- 右列 -->
        <div class="detail-right">
          <div class="rv-metrics">
            <div class="rv-metric">
              <div class="rv-metric__label">部署包</div>
              <div class="rv-metric__value">{{ job.packageCount }}</div>
            </div>
            <div class="rv-metric">
              <div class="rv-metric__label">反编译单元</div>
              <div class="rv-metric__value">{{ fmt(job.unitCount) }}</div>
            </div>
            <div class="rv-metric">
              <div class="rv-metric__label">类</div>
              <div class="rv-metric__value">{{ fmt(job.classCount) }}</div>
            </div>
            <div class="rv-metric">
              <div class="rv-metric__label">方法</div>
              <div class="rv-metric__value">{{ fmt(job.methodCount) }}</div>
            </div>
            <div class="rv-metric">
              <div class="rv-metric__label">类依赖边</div>
              <div class="rv-metric__value">{{ fmt(job.edgeCount) }}</div>
            </div>
            <div class="rv-metric">
              <div class="rv-metric__label">总耗时</div>
              <div class="rv-metric__value">{{ durationText }}</div>
            </div>
          </div>

          <div class="rv-card" style="margin-top: 12px">
            <div class="rv-card__header">
              <span class="rv-card__title">作业信息</span>
            </div>
            <div class="rv-card__body">
              <div class="rv-kv">
                <span class="rv-kv__k">来源类型</span>
                <span class="rv-value">{{ job.sourceType }}</span>
                <span class="rv-kv__k">来源路径</span>
                <span class="rv-value rv-mono">{{ job.sourcePath }}</span>
                <span class="rv-kv__k">创建时间</span>
                <span class="rv-value">{{ job.createdAt || "-" }}</span>
                <span class="rv-kv__k">开始时间</span>
                <span class="rv-value">{{ job.startedAt || "-" }}</span>
                <span class="rv-kv__k">结束时间</span>
                <span class="rv-value">{{ job.finishedAt || "-" }}</span>
              </div>
            </div>
          </div>

          <div class="rv-card" style="margin-top: 12px">
            <div class="rv-card__header">
              <span class="rv-card__title">产物</span>
              <span class="rv-muted">{{ artifacts.length }} 个</span>
              <!-- 【新增 2026-12-01】下载反编译源码包（zip 流式下载）。
                   原代码：无此按钮（此前产物区仅支持已登记 artifacts 下载，源码目录无法整包导出）。
                   @author niezhuangzhuang 更新时间 2026-12-01 -->
              <el-button size="small" text type="primary" style="margin-left: auto" @click="downloadSource">
                下载源码
              </el-button>
            </div>
            <div class="rv-card__body" style="padding: 8px 10px">
              <ArtifactTable :artifacts="artifacts" @download="handleDownload" @preview="handlePreview" />
            </div>
          </div>
        </div>
      </div>
    </div>

    <div v-else-if="!loading" class="rv-empty">
      <el-icon :size="28"><Warning /></el-icon>
      <div>作业不存在或已被删除</div>
      <el-button size="small" @click="goBack">返回列表</el-button>
    </div>

    <!-- 【新增 2026-12-01】反编译源码查看弹窗（类检索行「源码」操作打开）。
         原代码：无此组件引用。
         @author niezhuangzhuang 更新时间 2026-12-01 -->
    <SourceViewDialog v-model="sourceVisible" :job-id="jobId" :file="currentClass" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage, ElMessageBox } from "element-plus";
import { reverseApi } from "@/api/ReverseApi";
import {
  REVERSE_STAGES,
  STATUS_TEXT,
  type ReverseArtifact,
  type ReverseClassInfo,
  type ReverseJob,
  type ReverseReceipt,
  type ReverseStage,
  type ReverseStatus,
  // 【新增 2026-12-01】源码目录树节点类型（「项目模块」el-tree 数据）
  type SourceTreeNode,
} from "@/api/reverseTypes";
import StageTimeline from "@/components/reverse/StageTimeline.vue";
import ReceiptBadge from "@/components/reverse/ReceiptBadge.vue";
import ArtifactTable from "@/components/reverse/ArtifactTable.vue";
// 【新增 2026-12-01】反编译源码查看弹窗（类检索「源码」操作）
import SourceViewDialog from "@/components/reverse/SourceViewDialog.vue";
import "./reverse-shared.css";

const route = useRoute();
const router = useRouter();
const jobId = Number(route.params.id);

const loading = ref(true);
const job = ref<ReverseJob | null>(null);
const receipts = ref<ReverseReceipt[]>([]);
const artifacts = ref<ReverseArtifact[]>([]);
const logs = ref<string[]>([]);
const logAll = ref(false);

// 【改造 2026-12-01】原类检索状态 classKeyword/classes 随模块替换移除（表格不再被引用），
// 改为「项目模块」目录树状态：sourceTree=树数据、treeError=无源码空态、treeFilter=本地过滤关键字。
// 原代码：const classKeyword = ref(""); const classes = ref<ReverseClassInfo[]>([]);
// 问题：类检索表格展示不直观（用户反馈"没看到源码信息"），改为目录树形态。
// @author niezhuangzhuang 更新时间 2026-12-01
const sourceTree = ref<SourceTreeNode | null>(null);
const treeError = ref(false);
const treeLoading = ref(false);
const treeFilter = ref("");
const treeRef = ref();

// 【新增 2026-12-01】源码查看弹窗状态（类检索行「源码」操作）
const sourceVisible = ref(false);
const currentClass = ref<ReverseClassInfo | null>(null);

let timer: number | null = null;

const validateReceipt = computed(() => receipts.value.find((r) => r.stage === "VALIDATING") || null);
const failedStage = computed<ReverseStage | null>(() => {
  const bad = receipts.value.find((r) => r.status === "FAIL");
  return bad ? bad.stage : null;
});

const durationText = computed(() => {
  const j = job.value;
  if (!j?.startedAt) return "-";
  const start = new Date(j.startedAt.replace(" ", "T")).getTime();
  const end = j.finishedAt ? new Date(j.finishedAt.replace(" ", "T")).getTime() : Date.now();
  const sec = Math.max(0, Math.round((end - start) / 1000));
  if (sec < 60) return `${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  if (m < 60) return `${m}m${s ? s + "s" : ""}`;
  const h = Math.floor(m / 60);
  return `${h}h${m % 60}m`;
});

onMounted(async () => {
  await refreshAll();
  loading.value = false;
  // 【新增 2026-12-01】加载「项目模块」源码目录树（一次性整树，不随 5s 轮询刷新）
  loadTree();
  timer = window.setInterval(() => {
    if (job.value && (job.value.status === "RUNNING" || job.value.status === "QUEUED")) {
      refreshAll(true);
    }
  }, 5000);
});

onUnmounted(() => {
  if (timer) window.clearInterval(timer);
});

async function refreshAll(silent = false) {
  if (!silent) loading.value = true;
  try {
    const [j, r, a, l] = await Promise.all([
      reverseApi.getJob(jobId),
      reverseApi.getReceipts(jobId),
      reverseApi.getArtifacts(jobId),
      reverseApi.getLogs(jobId, logAll.value ? 500 : 20),
    ]);
    job.value = j;
    receipts.value = r;
    artifacts.value = a;
    logs.value = l;
  } catch (e: any) {
    if (!silent) ElMessage.error(e?.message || "加载详情失败");
  } finally {
    if (!silent) loading.value = false;
  }
}

async function toggleLogAll() {
  logAll.value = !logAll.value;
  logs.value = await reverseApi.getLogs(jobId, logAll.value ? 500 : 20);
}

/**
 * 【新增 2026-12-01】加载「项目模块」源码目录树（GET /reverse/jobs/{id}/source/tree）。
 * 旧作业无 src-decompiled/为空（后端 code=404）→ 置 treeError 显示
 * 「该作业无源码数据，重跑后可用」空态，不弹错误消息。
 * 原代码：无此方法（原类检索为按需 searchClasses 搜索）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
async function loadTree() {
  treeLoading.value = true;
  treeError.value = false;
  try {
    sourceTree.value = await reverseApi.getSourceTree(jobId);
  } catch {
    sourceTree.value = null;
    treeError.value = true;
  } finally {
    treeLoading.value = false;
  }
}

/**
 * 【新增 2026-12-01】默认展开层级：根节点 + 第一层目录
 * （根 path 为 ""，一并放入 default-expanded-keys）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
const defaultExpandedKeys = computed(() => {
  const t = sourceTree.value;
  if (!t) return [];
  return [t.path, ...t.children.filter((c) => c.dir).map((c) => c.path)];
});

/**
 * 【新增 2026-12-01】本地关键字过滤（el-tree filter-node-method，纯前端不调后端，
 * 保留原类检索的搜索价值）：按节点名包含匹配；祖先节点有匹配后代时 el-tree 自动保留。
 * 过滤时通过 :key 重建树并 default-expand-all，让匹配路径全部可见；清空后恢复默认展开层级。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
watch(treeFilter, (v) => treeRef.value?.filter(v));

function filterNode(query: string, data: SourceTreeNode) {
  if (!query) return true;
  return data.name.toLowerCase().includes(query.toLowerCase());
}

/**
 * 【新增 2026-12-01】树节点点击：仅 .java 叶子响应，复用类检索的 openSource 打开
 * 源码查看弹窗（构造 ReverseClassInfo 形状，无行号区间=从头查看）。
 * 原代码：无此方法（原类检索由表格「源码」操作列调用 openSource）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
function onNodeClick(data: SourceTreeNode) {
  if (!data.dir && data.name.toLowerCase().endsWith(".java")) {
    openSource({
      fqn: data.path,
      name: data.name,
      pkg: "",
      module: "",
      kind: "CLASS",
      methodCount: 0,
      filePath: data.path,
    });
  }
}

/**
 * 【新增 2026-12-01】打开反编译源码查看弹窗（原类检索行「源码」操作入口；
 * 【改造 2026-12-01】「项目模块」树 .java 叶子点击复用本方法）。
 * 原代码：无此方法。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
function openSource(row: ReverseClassInfo) {
  currentClass.value = row;
  sourceVisible.value = true;
}

/**
 * 【新增 2026-12-01】下载反编译源码包（zip 文件流，后端 StreamingResponseBody 流式打包）。
 * 【吸取 getPreviewUrl 修复教训】用 getBaseUrl()+完整路径的裸 URL（reverseApi.getSourceZipUrl
 * 已处理前缀），不能用 axios 相对前缀 /reverse 直接拼——web 模式下裸请求会落到 SPA fallback。
 * 本部署 jwt.enabled=false 免登录，裸请求无需 Authorization。
 * 原代码：无此方法。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
function downloadSource() {
  window.open(reverseApi.getSourceZipUrl(jobId), "_blank");
}

async function handlePreview(a: ReverseArtifact) {
  try {
    const url = await reverseApi.getPreviewUrl(a.id);
    if (!url) {
      ElMessage.warning("预览地址未返回（当前为 mock 模式，接入后端后可在线预览）");
      return;
    }
    window.open(url, "_blank");
  } catch (e: any) {
    ElMessage.error(e?.message || "获取预览地址失败");
  }
}

async function handleDownload(a: ReverseArtifact) {
  /**
   * 【修复 2026-11-24】downloadUrl → downloadArtifact（方案 B）
   * 原代码：const url = reverseApi.downloadUrl(a.id);
   *         const aEl = document.createElement("a");
   *         aEl.href = url; aEl.target = "_blank"; aEl.rel = "noreferrer"; aEl.click();
   * 问题：浏览器 <a> 裸请求下载不带 Authorization header，USE_MOCK=false 时
   *       后端 token 校验 401，下载失败。
   * 方案 B（用户已拍板）：改调 reverseApi.downloadArtifact(a.id)，前端 axios 取流
   *       （自动带凭证）+ blob 触发保存，后端零改动。
   * 更新时间：2026-11-24
   */
  await reverseApi.downloadArtifact(a.id);
}

async function handleCancel() {
  try {
    await ElMessageBox.confirm("确认取消该作业？容器会被终止并清理临时目录。", "取消作业", {
      type: "warning",
      confirmButtonText: "取消作业",
      cancelButtonText: "再想想",
    });
  } catch {
    return;
  }
  await reverseApi.cancelJob(jobId);
  ElMessage.success("已取消");
  refreshAll(true);
}

async function handleRerun() {
  await reverseApi.rerunJob(jobId);
  ElMessage.success("已重新入队");
  refreshAll(true);
}

function goBack() {
  router.push({ name: "reverseJobs" });
}
function goGraph() {
  router.push({ name: "reverseJobGraph", params: { id: jobId } });
}
function goChat() {
  router.push({ name: "reverseChat", query: { jobId: String(jobId) } });
}

function statusClass(s: ReverseStatus) {
  return `rv-status--${s.toLowerCase()}`;
}
function barClass(s: ReverseStatus) {
  if (s === "DONE") return "rv-progress__bar--done";
  if (s === "FAILED") return "rv-progress__bar--failed";
  return "";
}
function stageLabel(key: ReverseStage) {
  return REVERSE_STAGES.find((s) => s.key === key)?.label || key;
}
function fmt(n?: number) {
  return (n ?? 0).toLocaleString("zh-CN");
}
</script>

<style scoped>
.detail-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 420px;
  gap: 12px;
  max-width: 1400px;
  margin: 0 auto;
  align-items: start;
}
@media (max-width: 1200px) {
  .detail-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
.detail-error {
  margin-top: 12px;
  padding: 8px 10px;
  border-radius: 6px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.6;
}
.log-head-right {
  display: flex;
  align-items: center;
  gap: 6px;
}
.class-search {
  display: flex;
  gap: 8px;
}
/* 【新增 2026-12-01】「项目模块」目录树样式（原类检索表格无此样式）。
   @author niezhuangzhuang 更新时间 2026-12-01 */
.tree-wrap {
  margin-top: 10px;
  max-height: 460px;
  overflow: auto;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 6px 4px;
  background: #f8fafc;
}
.tree-node {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #334155;
}
.tree-node--java {
  color: #2563eb;
}
.tree-empty {
  margin-top: 10px;
  padding: 32px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 12.5px;
  border: 1px dashed #e2e8f0;
  border-radius: 6px;
}
</style>
