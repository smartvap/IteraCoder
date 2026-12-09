<template>
  <el-drawer v-model="visible" :title="`数据源详情：${detail?.dsName || ''}`" size="860px">
    <el-tabs v-model="detailTab">
      <!-- 概况 -->
      <el-tab-pane label="概况" name="overview">
        <el-descriptions v-if="detail" :column="2" border size="small">
          <el-descriptions-item label="dsId">{{ detail.dsId }}</el-descriptions-item>
          <el-descriptions-item label="名称">{{ detail.dsName }}</el-descriptions-item>
          <el-descriptions-item label="归属系统">{{ detail.systemCode || "-" }}</el-descriptions-item>
          <el-descriptions-item label="库类型">{{ detail.dbType }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="stateTag(detail.manageState)">{{ stateLabel(detail.manageState) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="属主组">{{ detail.ownerGroup || "-" }}</el-descriptions-item>
          <el-descriptions-item label="JDBC URL" :span="2">{{ detail.jdbcUrl }}</el-descriptions-item>
          <el-descriptions-item label="只读账号">{{ detail.readonlyUser }}</el-descriptions-item>
          <el-descriptions-item label="密码引用">{{ detail.readonlyPasswordRef }}</el-descriptions-item>
          <el-descriptions-item label="知识空间">{{ detail.spaceName || "未绑定" }}</el-descriptions-item>
          <el-descriptions-item label="空间绑定状态">
            <span>{{ detail.spaceBindState || "-" }}</span>
            <span v-if="detail.spaceBindError" class="ds-err">（{{ detail.spaceBindError }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="最大行数">{{ detail.limits?.maxRows ?? "-" }}</el-descriptions-item>
          <el-descriptions-item label="超时(秒)">{{ detail.limits?.maxSeconds ?? "-" }}</el-descriptions-item>
          <el-descriptions-item label="敏感字段策略">{{ detail.limits?.sensitivePolicy || "-" }}</el-descriptions-item>
          <el-descriptions-item label="允许 SELECT *">{{ detail.limits?.allowSelectStar ? "是" : "否" }}</el-descriptions-item>
          <el-descriptions-item label="备注" :span="2">{{ detail.remark || "-" }}</el-descriptions-item>
        </el-descriptions>
        <el-empty v-else description="加载中…" :image-size="60" />
      </el-tab-pane>

      <!-- 健康 -->
      <el-tab-pane label="健康" name="health">
        <div class="ds-tab-bar">
          <el-button size="small" type="primary" :loading="healthRunning" @click="runDetailHealth">立即检测</el-button>
          <el-select v-model="healthQuery.checkType" size="small" clearable placeholder="检查类型" style="width:150px" @change="loadHealthLogs">
            <el-option label="连通性" value="CONNECTIVITY" />
            <el-option label="健康检查" value="HEALTH" />
          </el-select>
        </div>
        <el-alert
          v-if="detail?.lastHealth && detail.lastHealth.checkResult !== 'PASS'"
          class="ds-mb"
          type="error"
          :closable="false"
          :title="detail.lastHealth.errorMessage || '最近一次健康检查未通过'"
        />
        <el-table :data="healthLogRows" border size="small">
          <el-table-column prop="checkType" label="类型" width="130" />
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.checkResult === 'PASS' ? 'success' : 'danger'">
                {{ row.checkResult }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="failureCategoryText" label="失败分类" width="150" />
          <el-table-column prop="errorMessage" label="错误" min-width="200" />
          <el-table-column prop="costMs" label="耗时(ms)" width="100" />
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ fmtDate(row.createTime) }}</template>
          </el-table-column>
        </el-table>
        <div class="ds-pager">
          <el-pagination
            v-model:current-page="healthQuery.page" v-model:page-size="healthQuery.pageSize"
            :total="healthTotal" layout="total, prev, pager, next" @change="loadHealthLogs"
          />
        </div>
      </el-tab-pane>

      <!-- 审计 -->
      <el-tab-pane label="审计" name="audit">
        <div class="ds-tab-bar">
          <el-input v-model="auditQuery.action" size="small" placeholder="按操作过滤，如 ENABLE" clearable style="width:220px" @keyup.enter="loadAuditLogs" />
          <el-button size="small" @click="loadAuditLogs">查询</el-button>
          <span class="ds-note">仅展示字段名与变更标记，不展示字段值（BR-002）</span>
        </div>
        <el-table :data="auditRows" border size="small">
          <el-table-column prop="action" label="操作" width="140" />
          <el-table-column prop="bizResult" label="结果" width="90" />
          <el-table-column prop="operatorId" label="操作人" width="100" />
          <!-- changeDetail 是 ChangeItem[]（{field,before,after,changed}）；只取 field，绝不渲染 before/after（BR-002） -->
          <el-table-column label="变更明细" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">{{ changeText(row) }}</template>
          </el-table-column>
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ fmtDate(row.createTime) }}</template>
          </el-table-column>
        </el-table>
        <div class="ds-pager">
          <el-pagination
            v-model:current-page="auditQuery.page" v-model:page-size="auditQuery.pageSize"
            :total="auditTotal" layout="total, prev, pager, next" @change="loadAuditLogs"
          />
        </div>
      </el-tab-pane>

      <!-- 空间绑定 -->
      <el-tab-pane label="空间绑定" name="space">
        <el-alert
          v-if="!spaceServiceOk"
          class="ds-mb"
          type="warning"
          :closable="false"
          title="知识库服务未接入：无法绑定或读取空间，请确认 llm-wiki 已启动并可访问"
        />
        <el-form label-width="100px">
          <el-form-item label="绑定空间">
            <el-select
              v-model="bindForm.spaceName" style="width:340px" clearable filterable
              allow-create default-first-option :disabled="!spaceServiceOk"
              placeholder="选择已有空间或输入新空间名"
            >
              <el-option
                v-for="s in spaceOpts" :key="s.name"
                :label="`${s.name}（${s.pageCount ?? 0} 页，已绑 ${s.boundDsCount ?? 0} 个数据源）`"
                :value="s.name"
              />
            </el-select>
            <el-checkbox v-model="bindForm.autoCreate" :disabled="!spaceServiceOk" class="ds-ml">空间不存在时自动创建</el-checkbox>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="binding" :disabled="!spaceServiceOk || !bindForm.spaceName" @click="doBind">
              绑定 / 重试
            </el-button>
          </el-form-item>
        </el-form>

        <el-alert
          v-if="bindResult"
          class="ds-mb"
          :type="bindResult.error ? 'error' : 'success'"
          :closable="false"
          :title="bindResult.error || (bindResult.created ? '空间已创建并绑定' : '绑定成功')"
        >
          <div v-if="bindResult.sharedDsCount" class="ds-test-line">
            该空间已被 {{ bindResult.sharedDsCount }} 个数据源共享（BR-004 N:1 复用）：
            {{ (bindResult.sharedDsList || []).join("、") }}
          </div>
        </el-alert>

        <el-divider content-position="left">当前空间共享情况</el-divider>
        <el-table :data="sharedRows" border size="small">
          <el-table-column prop="name" label="空间" width="180" />
          <el-table-column prop="boundDsCount" label="绑定数据源数" width="130" />
          <el-table-column prop="activeDsCount" label="其中启用数" width="120" />
          <el-table-column prop="shareStatus" label="状态" width="140" />
          <el-table-column label="数据源" min-width="220">
            <template #default="{ row }">
              {{ (row.boundDsList || []).map((x: any) => x.dsId).join("、") || "-" }}
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 运维概况 -->
      <el-tab-pane label="运维" name="ops">
        <el-alert
          v-if="ops?.degradation"
          class="ds-mb"
          type="warning"
          :closable="false"
          :title="`部分数据不可用：${ops.degradation}`"
        />
        <el-descriptions v-if="ops" :column="2" border size="small">
          <el-descriptions-item label="最近采集状态">{{ ops.lastCrawl?.status || "未接入" }}</el-descriptions-item>
          <el-descriptions-item label="最近采集时间">{{ ops.lastCrawl?.lastRunTime || "-" }}</el-descriptions-item>
          <el-descriptions-item label="待审阅数">{{ ops.pendingReviewCount ?? "-" }}</el-descriptions-item>
          <el-descriptions-item label="反馈数">{{ ops.feedbackCount ?? "-" }}</el-descriptions-item>
        </el-descriptions>
      </el-tab-pane>

      <!-- 智能体 -->
      <el-tab-pane label="智能体" name="agent">
        <el-alert
          class="ds-mb"
          type="info"
          :closable="false"
          title="注入表范围依赖 /sqlchat/datasources/{id}/schema，其 {id} 是 sqlchat 自有数据源的自增 id，与注册表 ds_id 不是同一 id 空间；设计 §6.8/§8.2 要求过渡期必须显式映射，而该映射尚未落地，故此处不做数值猜测（猜错会把别的数据源的表当作本数据源的注入范围），表结构暂不加载。当前为只读预览。"
        />
        <el-form label-width="110px">
          <el-form-item label="默认模型">
            <el-select v-model="agentCfg.model" clearable placeholder="跟随主模型" style="width:280px">
              <el-option v-for="m in modelOptions" :key="m" :label="m" :value="m" />
            </el-select>
          </el-form-item>
          <el-form-item label="wiki 空间">
            <el-input :model-value="detail?.spaceName || ''" disabled style="width:280px" placeholder="在「空间绑定」页签设置" />
          </el-form-item>
          <el-form-item label="注入表范围">
            <el-input :model-value="agentCfg.tables.join('、')" disabled type="textarea" :rows="2" style="width:520px" />
          </el-form-item>
        </el-form>
        <TableSchemaTree :ds-id="agentCfg.sqlchatDsId" v-model="agentCfg.tables" />
        <el-alert
          class="ds-mt"
          type="warning"
          :closable="false"
          title="该配置的持久化接口（GET/PUT /api/v1/sqlchat/agent-config）后端尚未实现，本页暂不做保存，仅作预览。"
        />
      </el-tab-pane>
    </el-tabs>
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch } from "vue"
import { ElMessage } from "element-plus"
import service from "@/http"
import TableSchemaTree from "@/components/TableSchemaTree.vue"
import {
  getDatasource, healthCheck, healthLogs, auditLogs, spaceOptions, bindSpace, opsSummary,
  type DsConfigDetail, type HealthCheckResult, type OpsSummary, type SpaceOption, type SpaceBindResult,
} from "@/api/DatasourceApi"
import { stateLabel, stateTag } from "@/utils/dsRules"

const props = defineProps<{ modelValue: boolean; dsId: string }>()
const emit = defineEmits<{
  (e: "update:modelValue", v: boolean): void
  (e: "refresh"): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit("update:modelValue", v),
})

const detailTab = ref("overview")
const detail = ref<DsConfigDetail | null>(null)

/* 健康 */
const healthRunning = ref(false)
const healthLogRows = ref<HealthCheckResult[]>([])
const healthTotal = ref(0)
const healthQuery = reactive({ page: 1, pageSize: 10, checkType: "" })

/* 审计 */
const auditRows = ref<any[]>([])
const auditTotal = ref(0)
const auditQuery = reactive({ page: 1, pageSize: 10, action: "" })

/* 空间 */
const spaceServiceOk = ref(true)
const spaceOpts = ref<SpaceOption[]>([])
const bindForm = reactive({ spaceName: "", autoCreate: false })
const binding = ref(false)
const bindResult = ref<SpaceBindResult | null>(null)
const sharedRows = ref<SpaceOption[]>([])

/* 运维 */
const ops = ref<OpsSummary | null>(null)

/* 智能体 */
const agentCfg = reactive<{ model: string; tables: string[]; sqlchatDsId: string | number | undefined }>({
  model: "",
  tables: [],
  sqlchatDsId: undefined,
})
const modelOptions = ref<string[]>([])

function fmtDate(s?: string) {
  if (!s) return ""
  const d = new Date(s)
  return isNaN(d.getTime()) ? s : d.toLocaleString("zh-CN")
}

/** 审计明细只拼接字段名 + 摘要，绝不取 before/after（BR-002） */
function changeText(row: any): string {
  const fields = (row?.changeDetail || []).map((c: any) => c?.field).filter(Boolean).join("、")
  const summary = row?.changeSummary || ""
  if (fields && summary) return `${summary}（${fields}）`
  return fields || summary || "-"
}

function resetState() {
  detailTab.value = "overview"
  detail.value = null
  healthLogRows.value = []
  healthTotal.value = 0
  healthQuery.page = 1
  healthQuery.checkType = ""
  auditRows.value = []
  auditTotal.value = 0
  auditQuery.page = 1
  auditQuery.action = ""
  bindResult.value = null
  bindForm.spaceName = ""
  bindForm.autoCreate = false
  sharedRows.value = []
  spaceServiceOk.value = true
  ops.value = null
  agentCfg.model = ""
  agentCfg.tables = []
  agentCfg.sqlchatDsId = undefined
}

/** 详情（用户点「详情」的直接后果）→ 按 G-1 前置检查 code */
async function loadDetail() {
  try {
    const res: any = await getDatasource(props.dsId)
    if (res?.code) {
      ElMessage.error(res.message || "加载数据源详情失败")
      if (res.code === 43001) {
        // DS_NOT_FOUND：关闭抽屉并让父页重拉列表（design §10）
        visible.value = false
        emit("refresh")
      }
      return
    }
    detail.value = res?.data || null
    bindForm.spaceName = detail.value?.spaceName || ""
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "加载数据源详情失败")
  }
}

/* 健康 */
async function runDetailHealth() {
  healthRunning.value = true
  try {
    const res: any = await healthCheck(props.dsId)
    if (res?.code) {
      ElMessage.error(res.message || "健康检测失败")
      return
    }
    detail.value = { ...(detail.value || {}), lastHealth: res?.data } as DsConfigDetail
    ElMessage.success("检测完成")
    await loadHealthLogs()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "健康检测失败")
  } finally {
    healthRunning.value = false
  }
}

/** 后台页签加载：静默降级，不弹 toast */
async function loadHealthLogs() {
  try {
    const res: any = await healthLogs(props.dsId, {
      page: healthQuery.page,
      pageSize: healthQuery.pageSize,
      checkType: healthQuery.checkType || undefined,
    })
    healthLogRows.value = res?.data?.records || []
    healthTotal.value = res?.data?.total || 0
  } catch {
    healthLogRows.value = []
    healthTotal.value = 0
  }
}

/* 审计 */
async function loadAuditLogs() {
  try {
    const res: any = await auditLogs(props.dsId, {
      page: auditQuery.page,
      pageSize: auditQuery.pageSize,
      action: auditQuery.action || undefined,
    })
    auditRows.value = res?.data?.records || []
    auditTotal.value = res?.data?.total || 0
  } catch {
    auditRows.value = []
    auditTotal.value = 0
  }
}

/* 空间 */
async function loadSpaceTab() {
  try {
    const res: any = await spaceOptions()
    const opts: SpaceOption[] = res?.data || []
    spaceOpts.value = opts
    // 后端不可用不返回错误码：只在「空列表 + 非 ok 的 message」时判定（ResultUtils.success 正常路径 message 恒为 "ok"）
    const msg = String(res?.message || "").trim()
    spaceServiceOk.value = !(opts.length === 0 && msg !== "" && msg.toLowerCase() !== "ok")
    sharedRows.value = opts.filter((s) => (s.boundDsCount ?? 0) > 0)
  } catch {
    spaceServiceOk.value = false
    spaceOpts.value = []
    sharedRows.value = []
  }
}

async function doBind() {
  binding.value = true
  bindResult.value = null
  try {
    const res: any = await bindSpace(props.dsId, {
      spaceName: bindForm.spaceName,
      autoCreate: bindForm.autoCreate,
      spaceTypes: ["table", "index", "doc"],
    })
    if (res?.code) {
      if (res.code === 43006) {
        // 绑定路径的确会以 43006 表达「服务不可用」（仍是 HTTP 200）
        spaceServiceOk.value = false
        bindResult.value = res?.data || null
        ElMessage.error(res.message || "知识库服务未接入，无法绑定空间")
        return
      }
      ElMessage.error(res.message || "绑定失败")
      return
    }
    bindResult.value = res?.data || null
    await loadDetail()
    await loadSpaceTab()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "绑定失败")
  } finally {
    binding.value = false
  }
}

/* 运维 */
async function loadOpsTab() {
  try {
    const res: any = await opsSummary(props.dsId)
    ops.value = res?.data || null
  } catch {
    ops.value = null
  }
}

/* 智能体：/chat/models 返回裸数组（无 BaseResponse 包装），拦截器已 return res.data */
async function loadModelOptions() {
  try {
    const res: any = await service.get("/chat/models")
    const d = Array.isArray(res) ? res : (res?.data ?? [])
    modelOptions.value = Array.isArray(d) ? d.map((x: any) => x?.name || String(x)) : []
  } catch {
    modelOptions.value = []
  }
}

/** 打开抽屉：重置自身状态并拉详情 */
watch(() => props.modelValue, (v) => {
  if (!v) return
  resetState()
  loadDetail()
})

/** 页签懒加载：避免打开抽屉就把 6 个接口全打一遍 */
watch(detailTab, (tab) => {
  if (!props.modelValue) return
  if (tab === "health") loadHealthLogs()
  else if (tab === "audit") loadAuditLogs()
  else if (tab === "space") loadSpaceTab()
  else if (tab === "ops") loadOpsTab()
  else if (tab === "agent" && modelOptions.value.length === 0) loadModelOptions()
})
</script>

<style scoped>
.ds-tab-bar { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.ds-pager { margin-top: 10px; display: flex; justify-content: flex-end; }
.ds-note { color: var(--el-text-color-secondary); font-size: 12px; }
.ds-mb { margin-bottom: 10px; white-space: pre-wrap; }
.ds-mt { margin-top: 10px; }
.ds-ml { margin-left: 12px; }
.ds-err { color: var(--el-color-danger); font-size: 12px; }
.ds-test-line { font-size: 12px; line-height: 1.7; }
</style>
