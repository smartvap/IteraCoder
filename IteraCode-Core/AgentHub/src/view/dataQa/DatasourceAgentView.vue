<template>
  <div class="ds-page">
    <div class="ds-head">
      <h2 class="ds-title">数据源与智能体配置</h2>
      <el-button type="primary" @click="openCreate">+ 新增数据源</el-button>
    </div>

    <div class="ds-search">
      <el-input v-model="q.keyword" placeholder="名称或 dsId" clearable style="width:200px" @keyup.enter="loadList" />
      <el-select v-model="q.dbType" placeholder="库类型" clearable style="width:180px" @change="loadList">
        <el-option v-for="o in dbTypeOptions" :key="o.dbType" :label="o.label || o.dbType" :value="o.dbType" />
      </el-select>
      <el-select v-model="q.manageState" placeholder="状态" clearable style="width:140px" @change="loadList">
        <el-option label="草稿" value="DRAFT" />
        <el-option label="启用" value="ACTIVE" />
        <el-option label="停用" value="DISABLED" />
      </el-select>
      <el-select v-model="q.spaceName" placeholder="知识空间" clearable filterable style="width:180px" @change="loadList">
        <el-option v-for="s in spaceOpts" :key="s.name" :label="s.name" :value="s.name" />
      </el-select>
      <el-button @click="loadList">查询</el-button>
      <el-button @click="resetQuery">重置</el-button>
    </div>

    <el-table :data="list" border stripe v-loading="loading" style="width:100%">
      <el-table-column prop="dsId" label="dsId" width="150" />
      <el-table-column prop="dsName" label="名称" min-width="150" />
      <el-table-column prop="systemCode" label="归属系统" width="110" />
      <el-table-column prop="dbType" label="库类型" width="150" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="stateTag(row.manageState)">{{ stateLabel(row.manageState) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="知识空间" min-width="130">
        <template #default="{ row }">
          <span v-if="row.spaceName">{{ row.spaceName }}</span>
          <el-tag v-else size="small" type="info" effect="plain">未绑定</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="健康" width="180">
        <template #default="{ row }">
          <DsHealthBadge :ds-id="row.dsId" :state="row.lastHealthState" :time="row.lastHealthTime" @checked="loadList" />
        </template>
      </el-table-column>
      <el-table-column label="更新时间" width="170">
        <template #default="{ row }">{{ fmtDate(row.updateTime) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="360" fixed="right">
        <template #default="{ row }">
          <el-button size="small" text type="primary" @click="openDetail(row.dsId)">详情</el-button>
          <el-button size="small" text type="primary" @click="openTestDialog(row)">测试</el-button>
          <el-button size="small" text type="primary" @click="openEdit(row)">编辑</el-button>
          <el-tooltip :content="enableReason(row)" :disabled="canEnableRow(row)" placement="top">
            <span>
              <el-button
                size="small" text type="success"
                :disabled="!canEnableRow(row)"
                @click="handleEnable(row)"
              >启用</el-button>
            </span>
          </el-tooltip>
          <el-button
            size="small" text type="warning"
            :disabled="!canDisableRow(row)"
            @click="handleDisable(row)"
          >停用</el-button>
          <el-button size="small" text type="danger" @click="handleDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="ds-pagination">
      <el-pagination
        v-model:current-page="q.page" v-model:page-size="q.pageSize"
        :total="total" :page-sizes="[10, 20, 50, 100]"
        layout="total, sizes, prev, pager, next"
        @change="loadList"
      />
    </div>

    <el-dialog v-model="formVisible" :title="isEdit ? '编辑数据源' : '新增数据源'" width="760px" top="6vh">
      <el-form :model="form" label-width="130px">
        <el-form-item label="dsId" required>
          <el-input v-model="form.dsId" :disabled="isEdit" placeholder="小写字母/数字/-/_，如 crm_main" />
          <div v-if="isEdit" class="ds-tip">dsId 注册后不可变更（BR-003）</div>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.dsName" />
        </el-form-item>
        <el-form-item label="归属系统">
          <el-input v-model="form.systemCode" placeholder="CRM / OA ..." />
        </el-form-item>
        <el-form-item label="库类型" required>
          <el-select v-model="form.dbType" style="width:100%">
            <el-option
              v-for="o in dbTypeOptions" :key="o.dbType"
              :label="o.label || o.dbType" :value="o.dbType"
              :disabled="o.providerReady === false"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="JDBC URL" required>
          <el-input v-model="form.jdbcUrl" placeholder="jdbc:mysql://host:3306/db" />
          <div v-if="form.jdbcUrl && hasEmbeddedCredential(form.jdbcUrl)" class="ds-tip ds-tip-error">
            连接串禁止内嵌账号密码，请放到只读账号与密码引用里
          </div>
        </el-form-item>
        <el-form-item label="驱动类名">
          <el-input v-model="form.driverClass" placeholder="留空按库类型推断" />
        </el-form-item>
        <el-form-item label="只读账号" required>
          <el-input v-model="form.readonlyUser" />
        </el-form-item>
        <el-form-item label="密码引用" required>
          <el-input v-model="form.readonlyPasswordRef" placeholder="${CRM_RO_PWD}" />
          <div class="ds-tip" :class="{ 'ds-tip-error': form.readonlyPasswordRef && !isEnvRef(form.readonlyPasswordRef) }">
            只接受 ${ENV} 形式的环境变量引用，禁止明文（BR-002）
          </div>
        </el-form-item>
        <el-form-item label="属主组">
          <el-input v-model="form.ownerGroup" />
        </el-form-item>
        <el-form-item label="知识空间">
          <el-select
            v-model="form.spaceName" style="width:100%" clearable filterable
            allow-create default-first-option placeholder="选择已有空间或输入新空间名"
          >
            <el-option v-for="s in spaceOpts" :key="s.name" :label="`${s.name}（${s.pageCount ?? 0} 页）`" :value="s.name" />
          </el-select>
          <div class="ds-tip">本页仅记录空间名；保存后请在「详情 → 空间」页签完成实际绑定与创建</div>
        </el-form-item>
        <el-form-item label="资源限制">
          <div class="ds-limits">
            <span>最大行数</span>
            <el-input-number v-model="form.limits!.maxRows" size="small" :min="1" :max="100000" controls-position="right" style="width:130px" />
            <span>超时(秒)</span>
            <el-input-number v-model="form.limits!.maxSeconds" size="small" :min="1" :max="600" controls-position="right" style="width:120px" />
            <el-checkbox v-model="form.limits!.allowSelectStar">允许 SELECT *</el-checkbox>
          </div>
        </el-form-item>
        <el-form-item label="敏感字段策略">
          <el-select v-model="form.limits!.sensitivePolicy" clearable style="width:220px">
            <el-option label="脱敏后返回" value="MASK" />
            <el-option label="拒绝执行" value="DENY" />
            <el-option label="按权限放行" value="ALLOW_BY_PERMISSION" />
          </el-select>
        </el-form-item>

        <el-divider content-position="left">白名单</el-divider>
        <WhitelistEditor v-model="form.whitelist" />

        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button @click="testFromForm">测试连接</el-button>
        <el-button type="primary" :loading="submitting" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="testVisible" title="测试连接" width="560px">
      <el-form :model="testForm" label-width="110px">
        <el-form-item label="数据源">
          <el-input v-model="testForm.dsId" placeholder="不填则只测连接串" />
        </el-form-item>
        <el-form-item label="库类型">
          <el-select v-model="testForm.dbType" style="width:100%">
            <el-option v-for="o in dbTypeOptions" :key="o.dbType" :label="o.label || o.dbType" :value="o.dbType" />
          </el-select>
        </el-form-item>
        <el-form-item label="JDBC URL">
          <el-input v-model="testForm.jdbcUrl" />
        </el-form-item>
        <el-form-item label="只读账号">
          <el-input v-model="testForm.readonlyUser" />
        </el-form-item>
        <el-form-item label="一次性密码">
          <el-input v-model="testForm.passwordForTest" type="password" show-password placeholder="仅本次测试使用，不落库" />
          <div class="ds-tip">已按配置的 ${ENV} 引用预填；也可改成明文临时测试（仅本次使用，不落库）</div>
        </el-form-item>
        <el-form-item label="超时(ms)">
          <el-input-number v-model="testForm.timeoutMs" :min="1000" :max="10000" controls-position="right" />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="testResult"
        :type="testResult.connectionOk ? 'success' : 'error'"
        :closable="false"
        :title="testResult.connectionOk ? '连接成功' : '连接失败'"
      >
        <div v-if="testResult.dialectIdentified" class="ds-test-line">识别方言：{{ testResult.dialectIdentified }}</div>
        <div v-if="testResult.failureCategoryText" class="ds-test-line">失败分类：{{ testResult.failureCategoryText }}</div>
        <div v-if="testResult.errorMessage" class="ds-test-line">错误：{{ testResult.errorMessage }}</div>
        <div v-if="testResult.failureSuggestion" class="ds-test-line">建议：{{ testResult.failureSuggestion }}</div>
        <div v-if="testResult.failureItems?.length" class="ds-test-line">
          未通过项：{{ testResult.failureItems.join("、") }}
        </div>
        <div v-if="testResult.costMs != null" class="ds-test-line">耗时：{{ testResult.costMs }}ms</div>
      </el-alert>

      <template #footer>
        <el-button @click="testVisible = false">关闭</el-button>
        <el-button type="primary" :loading="testing" @click="runTest">开始测试</el-button>
      </template>
    </el-dialog>

    <DatasourceDetailDrawer v-model="detailVisible" :ds-id="detailDsId" @refresh="loadList" />
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from "vue"
import { ElMessage, ElMessageBox } from "element-plus"
import { useRoute } from "vue-router"
import DsHealthBadge from "@/components/DsHealthBadge.vue"
import WhitelistEditor from "@/components/WhitelistEditor.vue"
import DatasourceDetailDrawer from "@/components/DatasourceDetailDrawer.vue"
import {
  pageDatasources, dbTypes, spaceOptions,
  enableDatasource, disableDatasource, deleteDatasource,
  registerDatasource, updateDatasource, testConnection,
  type DsConfig, type DsConfigSave, type DbTypeOption, type SpaceOption,
  type TestConnectionRequest, type HealthCheckResult,
} from "@/api/DatasourceApi"
import { canEnable, stateLabel, stateTag, isEnvRef, hasEmbeddedCredential } from "@/utils/dsRules"

const route = useRoute()
const loading = ref(false)
const list = ref<DsConfig[]>([])
const total = ref(0)
const dbTypeOptions = ref<DbTypeOption[]>([])
const spaceOpts = ref<SpaceOption[]>([])

const q = reactive({ keyword: "", dbType: "", manageState: "", spaceName: "", page: 1, pageSize: 20 })

function fmtDate(s?: string) {
  if (!s) return ""
  const d = new Date(s)
  return isNaN(d.getTime()) ? s : d.toLocaleString("zh-CN")
}

/** BR-001 启用门槛前置判定 */
function enableCheck(row: DsConfig) {
  return canEnable({
    manageState: row.manageState,
    readonlyUser: row.readonlyUser,
    readonlyPasswordRef: row.readonlyPasswordRef,
    whitelist: row.whitelist as any,
  })
}
function enableReason(row: DsConfig) {
  return enableCheck(row).reason
}
function canEnableRow(row: DsConfig) {
  return enableCheck(row).ok
}
function canDisableRow(row: DsConfig) {
  const s = (row.manageState ?? "").toUpperCase()
  return s === "ACTIVE" || s === "DRAFT"
}

async function loadList() {
  loading.value = true
  try {
    const res: any = await pageDatasources({
      page: q.page, pageSize: q.pageSize,
      keyword: q.keyword || undefined,
      dbType: q.dbType || undefined,
      manageState: q.manageState || undefined,
      spaceName: q.spaceName || undefined,
    })
    list.value = res?.data?.records || []
    total.value = res?.data?.total || 0
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "加载数据源失败")
  } finally {
    loading.value = false
  }
}

function resetQuery() {
  q.keyword = ""; q.dbType = ""; q.manageState = ""; q.spaceName = ""
  q.page = 1
  loadList()
}

async function loadMeta() {
  try {
    const r: any = await dbTypes()
    dbTypeOptions.value = r?.data || []
  } catch { dbTypeOptions.value = [] }
  try {
    const r: any = await spaceOptions()
    spaceOpts.value = r?.data || []
  } catch { spaceOpts.value = [] }
}

async function handleEnable(row: DsConfig) {
  try {
    await ElMessageBox.confirm(`确认启用「${row.dsName}」？将先做健康检查。`, "启用确认", { type: "warning" })
  } catch { return }
  try {
    const res: any = await enableDatasource(row.dsId, false)
    if (res?.code) {
      if (res.code === 43005) {
        // 健康检查未通过：给「强制启用」出口
        try {
          await ElMessageBox.confirm(
            `${res.message || "健康检查未通过"}\n\n是否跳过健康检查强制启用？（可能连不上）`,
            "健康检查未通过",
            { type: "error", confirmButtonText: "强制启用", cancelButtonText: "取消" },
          )
        } catch { return /* 用户取消 */ }
        const r2: any = await enableDatasource(row.dsId, true)
        if (r2?.code) {
          ElMessage.error(r2.message || "强制启用失败")
          return
        }
        ElMessage.warning(r2?.data?.warn || "已强制启用（未通过健康检查）")
        loadList()
        return
      }
      if (res.code === 43003) {
        ElMessage.error(res.message || "状态不允许启用，请刷新后重试")
        loadList()
        return
      }
      ElMessage.error(res.message || "启用失败")
      return
    }
    ElMessage.success("已启用")
    if (res?.data?.warn) ElMessage.warning(res.data.warn)
    loadList()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "启用失败")
  }
}

async function handleDisable(row: DsConfig) {
  try {
    await ElMessageBox.confirm(
      `停用「${row.dsName}」后，绑定到该数据源的知识空间将无法问答。确认停用？`,
      "停用确认",
      { type: "warning" },
    )
  } catch { return }
  try {
    const res: any = await disableDatasource(row.dsId)
    if (res?.code) {
      ElMessage.error(res.message || "停用失败")
      return
    }
    ElMessage.success("已停用")
    if (res?.data?.warn) ElMessage.warning(res.data.warn)
    loadList()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "停用失败")
  }
}

async function handleDelete(row: DsConfig) {
  try {
    const { value } = await ElMessageBox.prompt(
      `删除为软删，历史保留但不可再使用。请输入 dsId「${row.dsId}」确认：`,
      "危险操作",
      {
        confirmButtonText: "确认删除",
        cancelButtonText: "取消",
        inputPattern: new RegExp(`^${row.dsId}$`),
        inputErrorMessage: "输入与 dsId 不一致",
      },
    )
    if (value !== row.dsId) return
  } catch { return }
  try {
    const res: any = await deleteDatasource(row.dsId)
    if (res?.code) {
      ElMessage.error(res.message || "删除失败")
      return
    }
    ElMessage.success("已删除")
    loadList()
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "删除失败")
  }
}

const formVisible = ref(false)
const isEdit = ref(false)
const submitting = ref(false)

function emptyForm(): DsConfigSave {
  return {
    dsId: "",
    dsName: "",
    systemCode: "",
    dbType: "MYSQL",
    jdbcUrl: "",
    driverClass: "",
    readonlyUser: "",
    readonlyPasswordRef: "",
    ownerGroup: "",
    spaceName: "",
    spaceNames: [],
    whitelist: null,
    limits: { maxRows: 1000, maxSeconds: 30, sensitivePolicy: "MASK", allowSelectStar: false },
    remark: "",
  }
}

const form = ref<DsConfigSave>(emptyForm())

function openCreate() {
  isEdit.value = false
  form.value = emptyForm()
  formVisible.value = true
}

function openEdit(row: DsConfig) {
  isEdit.value = true
  form.value = {
    dsId: row.dsId,
    dsName: row.dsName,
    systemCode: row.systemCode,
    dbType: row.dbType,
    jdbcUrl: row.jdbcUrl,
    driverClass: row.driverClass,
    readonlyUser: row.readonlyUser,
    readonlyPasswordRef: row.readonlyPasswordRef,
    ownerGroup: row.ownerGroup,
    spaceName: row.spaceName,
    spaceNames: row.spaceNames || [],
    whitelist: (row.whitelist as any) || null,
    limits: row.limits
      ? { ...row.limits }
      : { maxRows: 1000, maxSeconds: 30, sensitivePolicy: "MASK", allowSelectStar: false },
    remark: row.remark,
    version: row.version,
  }
  formVisible.value = true
}

function validateForm(): string {
  const f = form.value
  if (!isEdit.value && !/^[a-z0-9][a-z0-9-_]*$/.test(f.dsId || "")) {
    return "dsId 必填，且只能是小写字母/数字/-/_，首字符为字母或数字"
  }
  if (!f.dsName?.trim()) return "名称必填"
  if (!f.dbType) return "库类型必填"
  if (!f.jdbcUrl?.trim()) return "JDBC URL 必填"
  if (hasEmbeddedCredential(f.jdbcUrl)) return "JDBC URL 禁止内嵌账号密码"
  if (!f.readonlyUser?.trim()) return "只读账号必填"
  if (!isEnvRef(f.readonlyPasswordRef)) return "密码引用必须是 ${ENV} 形式，禁止明文（BR-002）"
  return ""
}

/** 业务错误码 → 可读文案（BR-003 dsId 冲突 / 乐观锁冲突 43003） */
function saveErrorMessage(code?: number, msg?: string): string {
  if (code === 43002) return "dsId 已存在，禁止覆盖（BR-003）"
  if (code === 43003) return "版本冲突，该数据源已被他人修改，请刷新后重试"
  return msg || "保存失败"
}

async function submitForm() {
  const err = validateForm()
  if (err) {
    ElMessage.warning(err)
    return
  }
  submitting.value = true
  try {
    const res: any = isEdit.value
      ? await updateDatasource(form.value.dsId, form.value)
      : await registerDatasource(form.value)
    if (res?.code) {
      ElMessage.error(saveErrorMessage(res.code, res.message))
      if (res.code === 43003) {
        formVisible.value = false
        await loadList()
      }
      return
    }
    ElMessage.success(
      isEdit.value
        ? "已保存。注意：修改连接性字段会使状态回退为草稿，需重新启用。"
        : "已注册（默认草稿态，需健康检查通过后启用）",
    )
    formVisible.value = false
    await loadMeta()
    await loadList()
  } catch (e: any) {
    ElMessage.error(saveErrorMessage(e?.response?.data?.code, e?.response?.data?.message))
  } finally {
    submitting.value = false
  }
}

const testVisible = ref(false)
const testing = ref(false)
const testResult = ref<HealthCheckResult | null>(null)
const testForm = reactive<TestConnectionRequest>({
  dsId: "",
  dbType: "MYSQL",
  jdbcUrl: "",
  readonlyUser: "",
  passwordForTest: "",
  timeoutMs: 10000,
})

/** 对已有数据源测连接 */
function openTestDialog(row: DsConfig) {
  testResult.value = null
  testForm.dsId = row.dsId
  testForm.dbType = row.dbType
  testForm.jdbcUrl = row.jdbcUrl
  testForm.readonlyUser = row.readonlyUser
  // 后端 passwordForTest 必填，但也接受 ${ENV} 引用（服务端自行解析）；
  // 直接沿用该数据源配置里的引用，既不用手输也不暴露任何明文
  testForm.passwordForTest = row.readonlyPasswordRef || ""
  testVisible.value = true
}

/** 对编辑弹窗里尚未保存的表单值直接测连接 */
function testFromForm() {
  testResult.value = null
  testForm.dsId = isEdit.value ? form.value.dsId : ""
  testForm.dbType = form.value.dbType as string
  testForm.jdbcUrl = form.value.jdbcUrl
  testForm.readonlyUser = form.value.readonlyUser
  testForm.passwordForTest = form.value.readonlyPasswordRef || ""
  testVisible.value = true
}

async function runTest() {
  testResult.value = null
  if (!testForm.jdbcUrl?.trim()) {
    ElMessage.warning("请填写 JDBC URL")
    return
  }
  if (!testForm.passwordForTest?.trim()) {
    ElMessage.warning("请填写一次性密码，或直接填 ${ENV} 引用（后端会从环境变量解析）")
    return
  }
  testing.value = true
  try {
    const res: any = await testConnection({ ...testForm })
    if (res?.code) {
      ElMessage.error(res.message || "测试失败")
      return
    }
    testResult.value = res?.data || null
    if (testResult.value?.connectionOk) ElMessage.success("连接成功")
    else ElMessage.warning("连接失败，见弹窗详情")
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || "测试失败")
  } finally {
    testing.value = false
  }
}

const detailVisible = ref(false)
const detailDsId = ref("")

/** 详情抽屉的加载/状态全部封装在 DatasourceDetailDrawer 内（页面体积约束，plan:25） */
function openDetail(dsId: string) {
  detailDsId.value = dsId
  detailVisible.value = true
}

onMounted(async () => {
  await loadMeta()
  await loadList()
  // 支持 /data-qa/datasource?dsId=xxx 直达打开详情（计划 Task 18 Step 7 第 4 项）
  const q = route.query.dsId
  if (typeof q === "string" && q) openDetail(q)
})
</script>

<style scoped>
.ds-page { padding: 20px; }
.ds-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.ds-title { margin: 0; font-size: 18px; font-weight: 600; }
.ds-search { display: flex; gap: 10px; margin-bottom: 16px; flex-wrap: wrap; }
.ds-pagination { margin-top: 16px; display: flex; justify-content: flex-end; }
.ds-tip { color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; }
.ds-tip-error { color: var(--el-color-danger); }
.ds-limits { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ds-test-line { font-size: 12px; line-height: 1.7; }
</style>
