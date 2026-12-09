<template>
  <div class="rv-page">
    <!-- 顶栏 -->
    <div class="rv-toolbar">
      <div class="rv-toolbar-left">
        <h2 class="rv-title">逆向工程</h2>
        <span class="rv-subtitle">提交部署包 → 自动反编译解析 → 结构图与依赖分析</span>
      </div>
      <div class="rv-toolbar-right">
        <el-input
          v-model="query.name"
          placeholder="作业名 / 作业号"
          clearable
          size="small"
          style="width: 200px"
          @clear="handleSearch"
          @keyup.enter="handleSearch"
        />
        <el-select v-model="query.status" placeholder="全部状态" clearable size="small" style="width: 130px">
          <el-option v-for="(text, key) in STATUS_TEXT" :key="key" :label="text" :value="key" />
        </el-select>
        <el-button size="small" @click="handleSearch">查询</el-button>
        <el-button size="small" text @click="handleReset">重置</el-button>
        <el-button type="primary" size="small" @click="openCreate">
          <el-icon><Plus /></el-icon>
          <span style="margin-left: 4px">新建逆向作业</span>
        </el-button>
      </div>
    </div>

    <!-- 列表 -->
    <div class="rv-body" v-loading="loading">
      <div v-if="!loading && jobs.length === 0" class="rv-empty">
        <el-icon :size="28"><FolderOpened /></el-icon>
        <div>暂无逆向作业</div>
        <div class="rv-muted">上传部署包或填写服务器路径后提交，系统会自动完成六阶段逆向</div>
      </div>

      <div v-else class="job-list">
        <div v-for="job in jobs" :key="job.id" class="rv-job-card">
          <div class="job-head">
            <div class="job-head-left">
              <span class="rv-status" :class="statusClass(job.status)">{{ STATUS_TEXT[job.status] }}</span>
              <span class="job-name">{{ job.name }}</span>
              <span class="rv-muted rv-mono">{{ job.jobNo }}</span>
            </div>
            <div class="job-head-right">
              <span class="rv-muted">{{ job.createdAt || "-" }}</span>
            </div>
          </div>

          <div class="job-progress">
            <div class="rv-progress" style="flex: 1">
              <div class="rv-progress__bar" :class="barClass(job.status)" :style="{ width: job.progress + '%' }" />
            </div>
            <span class="job-progress-text">{{ job.progress }}%</span>
            <span v-if="job.stage" class="rv-muted">{{ stageLabel(job.stage) }}</span>
          </div>

          <div class="job-meta">
            <div class="rv-kv">
              <span class="rv-kv__k">来源</span>
              <span class="rv-value rv-mono" :title="job.sourcePath">{{ job.sourceType }} · {{ job.sourcePath }}</span>
              <span class="rv-kv__k">规模</span>
              <span class="rv-value">
                {{ job.packageCount }} 包 / {{ job.unitCount }} 单元 / {{ fmt(job.classCount) }} 类 /
                {{ fmt(job.methodCount) }} 方法 / {{ fmt(job.edgeCount) }} 依赖边
              </span>
            </div>
            <div v-if="job.errorMsg" class="job-error">{{ job.errorMsg }}</div>
          </div>

          <div class="job-actions">
            <el-button size="small" @click="goDetail(job)">查看详情</el-button>
            <el-button
              size="small"
              type="primary"
              :disabled="job.status !== 'DONE'"
              @click="goGraph(job)"
            >
              查看结构图
            </el-button>
            <el-button size="small" @click="goChat(job)">向它提问</el-button>
            <el-button
              v-if="job.status === 'RUNNING' || job.status === 'QUEUED'"
              size="small"
              type="warning"
              plain
              @click="handleCancel(job)"
            >
              取消
            </el-button>
            <el-button
              v-if="job.status === 'FAILED' || job.status === 'CANCELED'"
              size="small"
              plain
              @click="handleRerun(job)"
            >
              重新执行
            </el-button>
            <!-- 【新增 2026-12-01】删除按钮：危险红色样式（type=danger 与现有操作按钮风格一致），
                 删除作业及其全部关联数据并清理工作目录，不可恢复
                 原代码：无此按钮（此前历史作业只能取消/重跑，无法清理） -->
            <el-button size="small" type="danger" plain @click="handleDelete(job)">删除</el-button>
          </div>
        </div>

        <div class="job-pager">
          <el-pagination
            v-model:current-page="query.pageNum"
            v-model:page-size="query.pageSize"
            :total="total"
            :page-sizes="[5, 10, 20]"
            layout="total, prev, pager, next, sizes"
            size="small"
            @change="fetchList"
          />
        </div>
      </div>
    </div>

    <!-- 新建作业 -->
    <el-dialog v-model="createVisible" title="新建逆向作业" width="620px" :close-on-click-modal="false">
      <el-form :model="form" label-width="96px" size="small">
        <el-form-item label="作业名" required>
          <el-input v-model="form.name" maxlength="64" show-word-limit placeholder="例如：CRM UAT 48 包全量逆向" />
        </el-form-item>
        <el-form-item label="来源类型">
          <el-radio-group v-model="form.sourceType">
            <el-radio-button label="TAR">tar.gz</el-radio-button>
            <el-radio-button label="ZIP">zip</el-radio-button>
            <el-radio-button label="DIR">服务器目录</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="来源路径" required>
          <!-- 【改造 2026-11-24】路径输入改为可浏览选择：输入框旁加"浏览"按钮弹出选择对话框
               原代码：仅 <el-input v-model="form.sourcePath" placeholder="例如：D:/upload/CRM-project" />
               问题：手输路径不在白名单时提交才报错，且无法直观挑选目录/勾选包文件 -->
          <div class="source-row">
            <el-input v-model="form.sourcePath" placeholder="例如：D:/upload/CRM-project" />
            <el-button size="small" @click="openBrowse">浏览</el-button>
          </div>
          <div v-if="form.packages.length" class="form-hint">
            已勾选 {{ form.packages.length }} 个包文件，将只逆向选中的包（超阈值自动分批）
          </div>
          <div v-else class="form-hint">必须是服务端可读路径（本地任意目录均可，白名单限制已于 2026-11-24 停用）；也可点"浏览"选择</div>
        </el-form-item>
        <el-form-item label="高级选项">
          <div class="form-advanced">
            <el-checkbox v-model="form.embedSource">内联源码（不超过 300 类时，换机也能看源码）</el-checkbox>
            <div class="form-inline">
              <span class="rv-label">精简演示版（每包类数）</span>
              <el-input-number v-model="form.slimPerPackage" :min="0" :max="50" size="small" style="width: 110px" />
              <span class="rv-muted">0 = 不生成</span>
            </div>
          </div>
        </el-form-item>
        <el-form-item label="合规确认">
          <el-checkbox v-model="form.authorized">
            我确认已获得对该部署包进行逆向分析的授权
          </el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button size="small" @click="createVisible = false">取消</el-button>
        <el-button size="small" type="primary" :loading="creating" :disabled="!canSubmit" @click="handleCreate">
          提交作业
        </el-button>
      </template>
    </el-dialog>

    <!-- 【重构 2026-11-24】来源目录浏览选择对话框抽为公共组件 SourceBrowserDialog
         功能不变：逐级进入本地磁盘目录（白名单限制已于 2026-11-24 停用）；
         "逆向整个目录"=选当前目录（后端扫描全部包并自动分批）；
         勾选包文件后"仅逆向选中包"=只逆向勾选的文件。
         原代码：对话框模板/逻辑/样式内联在本文件（L168-229 等），问答页无法复用。 -->
    <SourceBrowserDialog
      v-model="browseVisible"
      dir-button-text="逆向整个目录"
      @confirm="handleBrowseConfirm"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { useRouter } from "vue-router";
import { ElMessage, ElMessageBox } from "element-plus";
import { reverseApi, USE_MOCK } from "@/api/ReverseApi";
import {
  REVERSE_STAGES,
  STATUS_TEXT,
  type ReverseJob,
  type ReverseJobQuery,
  type ReverseStage,
  type ReverseStatus,
  type SourceBrowserConfirmPayload,
} from "@/api/reverseTypes";
import SourceBrowserDialog from "@/components/reverse/SourceBrowserDialog.vue";
import "./reverse-shared.css";

const router = useRouter();

const loading = ref(false);
const creating = ref(false);
const jobs = ref<ReverseJob[]>([]);
const total = ref(0);

const query = reactive<ReverseJobQuery>({ name: "", status: "", pageNum: 1, pageSize: 10 });

const createVisible = ref(false);
const form = reactive({
  name: "",
  sourceType: "TAR" as "TAR" | "ZIP" | "DIR",
  sourcePath: "",
  /**
   * 【新增 2026-11-24】勾选的包文件绝对路径列表（浏览选择器回填）。
   * 非空=只逆向选中的包；空=整目录（后端扫描包文件并自动分批）。
   * 原代码：无此字段。
   */
  packages: [] as string[],
  authorized: false,
  embedSource: true,
  slimPerPackage: 0,
});

// 【适配 2026-11-24】浏览选择对话框改为公共组件 SourceBrowserDialog，本页只保留显示状态
// 原代码：browseVisible/browseLoading/browseResult/checkedFiles 四个状态 + loadBrowse/
//         enterDir/goParent/confirmBrowseDir/confirmBrowseFiles 五个函数均在本页维护。
const browseVisible = ref(false);

const canSubmit = computed(
  () => !!form.name.trim() && !!form.sourcePath.trim() && form.authorized && !creating.value
);

onMounted(fetchList);

async function fetchList() {
  loading.value = true;
  try {
    const res = await reverseApi.listJobs({ ...query });
    jobs.value = res.records;
    total.value = res.total;
  } catch (e: any) {
    ElMessage.error(e?.message || "加载作业列表失败");
  } finally {
    loading.value = false;
  }
}

function handleSearch() {
  query.pageNum = 1;
  fetchList();
}

function handleReset() {
  query.name = "";
  query.status = "";
  query.pageNum = 1;
  fetchList();
}

function openCreate() {
  form.name = "";
  form.sourceType = "TAR";
  form.sourcePath = "";
  form.packages = []; // 【适配 2026-11-24】重置勾选包列表
  form.authorized = false;
  form.embedSource = true;
  form.slimPerPackage = 0;
  createVisible.value = true;
}

/**
 * 【新增 2026-11-24】打开浏览选择对话框：从本地磁盘根（盘符列表）开始逐级进入。
 * 原代码：无此函数（此前只能手输来源路径）。
 */
function openBrowse() {
  browseVisible.value = true;
}

/**
 * 【适配 2026-11-24】浏览对话框确认回调（公共组件 SourceBrowserDialog emit confirm）。
 * 行为与原 confirmBrowseDir/confirmBrowseFiles 一致：回填 sourcePath 与 packages
 * （packages 空=逆向整个目录，后端扫描全部包并自动分批；非空=只逆向选中包），
 * 浏览选中的必为目录，同步来源类型（仍可手动改）。
 * 原代码：confirmBrowseDir()/confirmBrowseFiles() 两个函数分别处理，逻辑内联本页。
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
function handleBrowseConfirm(payload: SourceBrowserConfirmPayload) {
  form.sourcePath = payload.sourcePath;
  form.packages = [...payload.packages];
  form.sourceType = "DIR";
}

/**
 * 【适配 2026-11-24】提交作业并适配多作业返回
 * 原代码：
 *   const job = await reverseApi.createJob({...});
 *   ElMessage.success(`作业已提交：${job.jobNo}`);
 * 问题：1) 后端业务失败（如路径不在白名单）时 unwrap 旧实现返回 null，读 job.jobNo
 *          崩溃 Cannot read properties of null (reading 'jobNo')（unwrap 已修复为抛错，
 *          本函数 catch 即可显示后端真实错误）；
 *       2) createJob 现返回作业数组（勾选包/目录分批时为多条），单条取值方式失效。
 * 修复：提交带 packages（勾选文件列表）；成功后遍历数组，多条提示"已提交 N 个作业"，
 *       单条保持"作业已提交：jobNo"。
 */
async function handleCreate() {
  creating.value = true;
  try {
    // 局部命名 created，避免与外层 jobs 列表 ref 重名
    const created = await reverseApi.createJob({
      name: form.name.trim(),
      sourceType: form.sourceType,
      sourcePath: form.sourcePath.trim(),
      packages: form.packages.length ? [...form.packages] : undefined,
      authorized: form.authorized,
      options: { slimPerPackage: form.slimPerPackage, embedSource: form.embedSource },
    });
    createVisible.value = false;
    if (created.length > 1) {
      ElMessage.success(`已提交 ${created.length} 个作业：${created.map((j) => j.jobNo).join("、")}`);
    } else {
      ElMessage.success(`作业已提交：${created[0]?.jobNo ?? ""}`);
    }
    if (USE_MOCK) {
      jobs.value = [...created, ...jobs.value];
      total.value += created.length;
    } else {
      handleSearch();
    }
  } catch (e: any) {
    ElMessage.error(e?.message || "提交失败");
  } finally {
    creating.value = false;
  }
}

async function handleCancel(job: ReverseJob) {
  try {
    await ElMessageBox.confirm(
      `确认取消「${job.name}」？取消后容器会被终止并清理临时目录。`,
      "取消作业",
      { type: "warning", confirmButtonText: "取消作业", cancelButtonText: "再想想" }
    );
  } catch {
    return;
  }
  try {
    await reverseApi.cancelJob(job.id);
    ElMessage.success("已取消");
    fetchList();
  } catch (e: any) {
    ElMessage.error(e?.message || "取消失败");
  }
}

async function handleRerun(job: ReverseJob) {
  try {
    await reverseApi.rerunJob(job.id);
    ElMessage.success("已重新入队");
    fetchList();
  } catch (e: any) {
    ElMessage.error(e?.message || "重跑失败");
  }
}

/**
 * 【新增 2026-12-01】删除历史作业：确认弹窗（提示不可恢复）→ DELETE API → 成功后刷新列表；
 * 失败时 ElMessage.error 展示后端真实错误信息（unwrap 已抛出后端 msg）。
 * 确认按钮用 confirmButtonClass 标红色（el-button--danger），与危险操作语义一致。
 * 原代码：无此函数（此前历史作业只能取消/重跑，无法清理）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
async function handleDelete(job: ReverseJob) {
  try {
    await ElMessageBox.confirm(
      `确认删除「${job.name}」？作业及其回执、产物、类索引、依赖边等全部关联数据与工作目录将被删除，不可恢复。`,
      "删除作业",
      {
        type: "warning",
        confirmButtonText: "确认删除",
        cancelButtonText: "再想想",
        confirmButtonClass: "el-button--danger",
      }
    );
  } catch {
    return; // 用户点取消/关闭，不执行删除
  }
  try {
    await reverseApi.deleteJob(job.id);
    ElMessage.success(`已删除作业「${job.name}」`);
    fetchList();
  } catch (e: any) {
    ElMessage.error(e?.message || "删除失败");
  }
}

function goDetail(job: ReverseJob) {
  router.push({ name: "reverseJobDetail", params: { id: job.id } });
}

function goGraph(job: ReverseJob) {
  router.push({ name: "reverseJobGraph", params: { id: job.id } });
}

function goChat(job: ReverseJob) {
  router.push({ name: "reverseChat", query: { jobId: String(job.id) } });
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
.job-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1180px;
  margin: 0 auto;
}
.job-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}
.job-head-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.job-name {
  font-size: 13.5px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.job-progress {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.job-progress-text {
  font-size: 12px;
  color: #6b7280;
  width: 38px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.job-meta {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.job-error {
  padding: 7px 10px;
  border-radius: 6px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.6;
}
.job-actions {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid #f1f5f9;
}
.job-pager {
  display: flex;
  justify-content: flex-end;
  padding: 4px 0 12px;
}
.form-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: #9ca3af;
  line-height: 1.5;
}
.form-advanced {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.form-inline {
  display: flex;
  align-items: center;
  gap: 8px;
}
/* 【新增 2026-11-24】来源路径行样式（浏览对话框样式已随公共组件 SourceBrowserDialog 迁出） */
.source-row {
  display: flex;
  gap: 8px;
  width: 100%;
}
</style>
