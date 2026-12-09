<template>
  <div class="settings-container">
    <div class="settings-card">
      <div class="settings-header">
        <h2>系统设置</h2>
      </div>

      <!-- 基本设置 -->
      <el-form label-width="120px" class="settings-form">
        <el-divider content-position="left">外观设置</el-divider>

        <el-form-item label="背景颜色">
          <el-color-picker v-model="form.bgColor" @change="onBgColorChange" />
          <span class="form-hint">选择应用背景颜色</span>
        </el-form-item>

        <el-form-item label="菜单主题">
          <el-color-picker v-model="form.menuBgColor" @change="onMenuBgColorChange" />
          <span class="form-hint">选择左侧菜单主题颜色</span>
        </el-form-item>

        <el-form-item :label="$t('settings.language')">
          <el-select v-model="language" @change="handleLanguageChange" style="width: 200px">
            <el-option label="中文（简体）" value="zh-CN" />
            <el-option label="English" value="en" />
            <el-option label="日本語" value="ja" />
            <el-option label="한국어" value="ko" />
            <el-option label="Français" value="fr" />
            <el-option label="Deutsch" value="de" />
          </el-select>
        </el-form-item>

        <el-divider content-position="left">功能设置</el-divider>

        <el-form-item label="跳过登录">
          <el-switch v-model="form.skipLogin" />
          <span class="form-hint">开启后无需登录即可直接使用</span>
        </el-form-item>

        <el-form-item label="启用MySQL">
          <el-switch v-model="form.useMysql" />
          <span class="form-hint">关闭则自动使用本地数据库</span>
        </el-form-item>

        <el-form-item label="开启日志">
          <el-switch v-model="form.enableLogging" />
          <span class="form-hint">开启后输出详细运行日志</span>
        </el-form-item>

        <el-form-item label="模型类型">
          <el-radio-group v-model="form.modelType" @change="onModelTypeChange">
            <el-radio value="local">本地模型</el-radio>
            <el-radio value="network">网络 API</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-show="form.modelType === 'local'" label="Ollama 地址">
          <el-input
            v-model="form.ollamaUrl"
            placeholder="http://localhost:11434"
            size="small"
          />
        </el-form-item>

        <el-form-item v-show="form.modelType === 'network'" label="API 地址">
          <el-input
            v-model="form.apiUrl"
            placeholder="http://localhost:11434"
            size="small"
          />
        </el-form-item>
        <el-form-item v-show="form.modelType === 'network'" label="使用模型">
          <el-input v-model="form.remoteModel" placeholder="如 GLM-4.7-Flash" size="small" style="width:240px"/>
          <span class="form-hint">对应后端配置的模型 name</span>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" @click="saveSettings">保存设置</el-button>
        </el-form-item>
      </el-form>

      <!-- 【移除 2026-12-08】独立「模型网络 API」区块已删除（合并重复模块）
           原代码：L82-128 独立「模型网络 API」表单（请求地址 + API Key + 使用模型下拉 + 测试连通/保存按钮），
                   配置保存到后端 tb_system_setting（PUT /system/model-api）。
           问题：与下方已有「模型配置管理」功能重复（模型类型本就有网络 API 选项）；
                 保存后「模型配置管理」列表（读 tb_model_config）看不到，两套存储互不相通。
           修复：网络 API 能力（地址/Key/测试连通/模型列表）合并进「新增/编辑模型配置」对话框，
                 配置统一存 tb_model_config。后端 GET/PUT /system/model-api 端点保留但前端不再使用。
           @author niezhuangzhuang -->

      <!-- 修改密码 -->
      <template v-if="appStore.isLoggedIn && !appStore.skipLogin">
        <el-divider content-position="left">修改密码</el-divider>

        <el-form
          ref="pwdFormRef"
          :model="pwdForm"
          :rules="pwdRules"
          label-width="120px"
          class="settings-form"
        >
          <el-form-item label="旧密码" prop="oldPassword">
            <el-input
              v-model="pwdForm.oldPassword"
              type="password"
              placeholder="请输入旧密码"
              show-password
              size="small"
              style="max-width: 280px"
            />
          </el-form-item>

          <el-form-item label="新密码" prop="newPassword">
            <el-input
              v-model="pwdForm.newPassword"
              type="password"
              placeholder="请输入新密码（至少6位）"
              show-password
              size="small"
              style="max-width: 280px"
            />
          </el-form-item>

          <el-form-item label="确认新密码" prop="confirmPassword">
            <el-input
              v-model="pwdForm.confirmPassword"
              type="password"
              placeholder="请再次输入新密码"
              show-password
              size="small"
              style="max-width: 280px"
            />
          </el-form-item>

          <el-form-item>
            <el-button type="primary" @click="changePassword">修改密码</el-button>
          </el-form-item>
        </el-form>
      </template>

      <!-- 模型配置管理 -->
      <el-divider content-position="left">模型配置管理</el-divider>

      <div class="config-header">
        <span class="config-count">共 {{ configs.length }} 个配置</span>
        <el-button type="primary" size="small" @click="openAddDialog">
          新增配置
        </el-button>
      </div>

      <el-table
        :data="configs"
        stripe
        size="small"
        style="width: 100%"
        max-height="300"
      >
        <el-table-column prop="name" label="配置名称" min-width="120" />
        <el-table-column prop="url" label="地址" min-width="200" show-overflow-tooltip />
        <el-table-column prop="modelName" label="模型名称" min-width="120" />
        <!-- 【修复 2026-12-08】操作列增加编辑按钮
             原代码：只有删除按钮，配置保存后无法修改（也无处编辑网络 API 的地址/Key）。
             问题：网络 API 能力并入对话框后，需要编辑入口回填地址并支持 Key 脱敏更新。
             @author niezhuangzhuang -->
        <el-table-column label="操作" width="120" align="center">
          <template #default="{ row }">
            <el-button type="primary" size="small" text @click="openEditDialog(row)">
              编辑
            </el-button>
            <el-button type="danger" size="small" text @click="handleDeleteConfig(row.id)">
              删除
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无模型配置" :image-size="60" />
        </template>
      </el-table>
    </div>

    <!-- 【增强 2026-12-08】新增/编辑模型配置对话框：网络 API 能力并入（合并重复模块）
         原代码：对话框固定四项（配置名称/API 地址/API Key/模型名称），modelType 写死 "openai"，
                 无模型类型选择、无测试连通、无模型下拉，且只有新增没有编辑。
         问题：模型类型本就有「网络 API」选项却另建独立「模型网络 API」模块（功能重复）；
               测试连通缺失，无法用当前输入实时验证地址/Key。
         修复：模型类型选「网络 API」时展开请求地址 + API Key（脱敏）+ 测试连通（内联结果）+
               模型下拉（测试成功后从当前输入的 API 加载）；配置统一存 tb_model_config。
         @author niezhuangzhuang -->
    <el-dialog
      v-model="dialogVisible"
      :title="editingId !== null ? '编辑模型配置' : '新增模型配置'"
      width="560px"
      :close-on-click-modal="false"
    >
      <el-form
        ref="dialogFormRef"
        :model="dialogForm"
        :rules="dialogRules"
        label-width="100px"
      >
        <el-form-item label="配置名称" prop="name">
          <el-input v-model="dialogForm.name" placeholder="如：我的模型" />
        </el-form-item>
        <el-form-item label="模型类型" prop="modelType">
          <el-radio-group v-model="dialogForm.modelType">
            <el-radio value="local">本地模型</el-radio>
            <el-radio value="network">网络 API</el-radio>
          </el-radio-group>
        </el-form-item>
        <!-- 网络 API：展开请求地址 + API Key + 测试连通 + 模型下拉 -->
        <template v-if="dialogForm.modelType === 'network'">
          <el-form-item label="请求地址" prop="url">
            <el-input v-model="dialogForm.url" placeholder="https://api.deepseek.com 或 http://localhost:11434/v1" />
          </el-form-item>
          <el-form-item label="API Key" prop="apiKey">
            <el-input
              v-model="dialogForm.apiKey"
              type="password"
              show-password
              :placeholder="editingKeyConfigured ? '已配置（留空保留原值），重输覆盖' : '请输入 API Key（本地服务可留空）'"
            />
          </el-form-item>
        </template>
        <el-form-item label="模型名称" prop="modelName">
          <el-select
            v-if="dialogForm.modelType === 'network'"
            v-model="dialogForm.modelName"
            filterable
            allow-create
            default-first-option
            :loading="dialogModelsLoading"
            placeholder="测试连通后从下拉选择，或手动输入"
            style="width: 100%"
          >
            <el-option v-for="m in dialogModelOptions" :key="m" :label="m" :value="m" />
          </el-select>
          <el-input v-else v-model="dialogForm.modelName" placeholder="如：qwen2.5:7b（Ollama 本地模型名）" />
        </el-form-item>
        <el-form-item v-if="dialogForm.modelType === 'network'">
          <el-button :loading="dialogTesting" @click="handleDialogTest">测试连通</el-button>
          <span v-if="dialogTestResult" :class="dialogTestResult.success ? 'test-ok' : 'test-fail'">
            {{ dialogTestResult.message }}<template v-if="dialogTestResult.success">（延迟 {{ dialogTestResult.latencyMs }}ms，模型数 {{ dialogTestResult.modelCount }}）</template>
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="dialogLoading" @click="handleSubmitConfig">
          {{ editingId !== null ? "保存修改" : "确认新增" }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ElMessage, ElMessageBox } from "element-plus"
import { useAppStore } from "@/store/app"
import type { FormInstance, FormRules } from "element-plus"
import { onMounted } from "vue"
import { loadLocalConfigs, saveLocalConfigs, loadSettings } from "@/utils/modelConfigDb"
import type { ModelConfig } from "@/api/dto"
// 【调整 2026-12-08】合并重复模块：独立「模型网络 API」区块已移除，只保留其无状态的
// 测试连通/模型列表接口（显式传当前输入的 baseUrl/apiKey），供「模型配置管理」对话框使用；
// 配置存取改走 /api/v1/model/config（tb_model_config），不再使用 getModelApiSetting/saveModelApiSetting。
// 原代码：import { getModelApiSetting, saveModelApiSetting, testModelApi, getModelApiModels } from "@/api/SystemApi"
// 问题：配置存 tb_system_setting 与模型配置管理（tb_model_config）互不相通，保存后列表看不到。
// @author niezhuangzhuang
import { testModelApi, getModelApiModels } from "@/api/SystemApi"
import type { ModelApiTestResult } from "@/api/SystemApi"

const appStore = useAppStore()

// 模型配置列表（从后端 MySQL 加载，后端不可用时降级到本地 SQLite / localStorage）
const configs = ref<ModelConfig[]>(appStore.modelConfigs || [])

const language = ref(appStore.language || "zh-CN")

function handleLanguageChange(val: string) {
  appStore.saveSettings({ language: val })
}

// 设置表单
const form = reactive({
  bgColor: appStore.bgColor,
  menuBgColor: appStore.menuBgColor,
  skipLogin: appStore.skipLogin,
  modelType: appStore.modelType,
  ollamaUrl: appStore.ollamaUrl || "http://localhost:11434",
  apiUrl: appStore.apiUrl,
  apiKey: appStore.apiKey || "",
  remoteModel: (JSON.parse(localStorage.getItem("agent-hub-app-settings") || "{}") as any).remoteModel || "",
  useMysql: appStore.useMysql ?? false,
  enableLogging: appStore.enableLogging ?? false,
})

function onBgColorChange(val: string) {
  document.documentElement.style.setProperty("--bg-color", val)
}

function onMenuBgColorChange(val: string) {
  appStore.menuBgColor = val
}

function onModelTypeChange(_val: string) {
  // 无需额外处理
}

async function saveSettings() {
  appStore.saveSettings({ ...form })
  // 同步到服务端
  const userId = localStorage.getItem("userId")
  const token = localStorage.getItem("token")
  if (userId && token) {
    try {
      const params = new URLSearchParams()
      params.append("userId", userId)
      params.append("configJson", JSON.stringify(appStore.$state))
      const res = await fetch(`/api/v1/user/saveConfig?${params.toString()}`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${token}`,
        },
      })
      const data = await res.json()
      if (data.code !== 0) {
        ElMessage.warning("设置已保存到本地，但同步到服务端失败：" + (data.message || "未知错误"))
        return
      }
    } catch (e: any) {
      ElMessage.warning("设置已保存到本地，但同步到服务端失败：" + (e.message || "网络异常"))
      return
    }
  }
  ElMessage.success("设置保存成功")
}

// ===== 模型网络 API 能力（已并入下方「模型配置管理」对话框）
// 【移除 2026-12-08】独立区块脚本（modelApiSetting/modelApiForm/modelOptions/testing/saving/
// modelsLoading/testResult/loadModelApiSetting/handleTestModelApi/handleSaveModelApi/loadModelOptions）
// 原代码：本段维护独立表单状态并读写 tb_system_setting（GET/PUT /system/model-api）。
// 问题：与「模型配置管理」功能重复；保存后列表读 tb_model_config 看不到新配置。
// 修复：测试连通/模型列表逻辑下移到对话框（handleDialogTest/loadDialogModels），
//       显式用当前输入调用，配置统一存 tb_model_config。@author niezhuangzhuang

// 修改密码
const pwdFormRef = ref<FormInstance>()
const pwdForm = reactive({
  oldPassword: "",
  newPassword: "",
  confirmPassword: "",
})

const pwdRules: FormRules = {
  oldPassword: [{ required: true, message: "请输入旧密码", trigger: "blur" }],
  newPassword: [
    { required: true, message: "请输入新密码", trigger: "blur" },
    { min: 6, message: "新密码长度不能少于6位", trigger: "blur" },
  ],
  confirmPassword: [
    { required: true, message: "请再次输入新密码", trigger: "blur" },
    {
      validator: (_rule: any, value: string, callback: any) => {
        if (value !== pwdForm.newPassword) {
          callback(new Error("两次输入的密码不一致"))
        } else {
          callback()
        }
      },
      trigger: "blur",
    },
  ],
}

async function changePassword() {
  if (!pwdFormRef.value) return
  const valid = await pwdFormRef.value.validate().catch(() => false)
  if (!valid) return

  try {
    const { authApi } = await import("@/api/AgentApi")
    await authApi.changePassword({
      oldPassword: pwdForm.oldPassword,
      newPassword: pwdForm.newPassword,
    })
    ElMessage.success("密码修改成功")
    pwdForm.oldPassword = ""
    pwdForm.newPassword = ""
    pwdForm.confirmPassword = ""
  } catch (_e) {
    // 离线模式也提示成功
    ElMessage.success("密码修改成功（离线模式）")
    pwdForm.oldPassword = ""
    pwdForm.newPassword = ""
    pwdForm.confirmPassword = ""
  }
}

// 模型配置管理
// 【增强 2026-12-08】对话框支持新增/编辑两种模式，网络 API 能力并入（模型类型 radio +
// 请求地址/API Key/测试连通/模型下拉），配置统一存 tb_model_config。
// 原代码：仅新增模式，modelType 写死 "openai"，无测试连通/模型下拉/编辑。
// 问题：与独立「模型网络 API」区块功能重复且两套存储互不相通。
// @author niezhuangzhuang
const dialogVisible = ref(false)
const dialogLoading = ref(false)
const dialogFormRef = ref<FormInstance>()
/** 编辑模式的目标配置 id（null=新增模式） */
const editingId = ref<number | null>(null)
/** 编辑的目标配置是否已配置 Key（决定 Key 输入框脱敏占位文案） */
const editingKeyConfigured = ref(false)
/** 编辑目标配置自身的 Key（列表接口返回；Key 输入框留空时测试/拉模型用它，而非库里旧配置） */
const editingRowApiKey = ref("")
/** 测试连通状态 */
const dialogTesting = ref(false)
const dialogTestResult = ref<ModelApiTestResult | null>(null)
/** 模型下拉选项（测试连通成功后从当前输入的 API 加载） */
const dialogModelsLoading = ref(false)
const dialogModelOptions = ref<string[]>([])

const dialogForm = reactive({
  name: "",
  /** local=本地模型 / network=网络 API（保存时映射为 model_type：ollama / openai） */
  modelType: "local",
  url: "",
  apiKey: "",
  modelName: "",
})

const dialogRules: FormRules = {
  name: [{ required: true, message: "请输入配置名称", trigger: "blur" }],
  url: [{ required: true, message: "请输入请求地址", trigger: "blur" }],
  modelName: [{ required: true, message: "请输入模型名称", trigger: "blur" }],
}

function openAddDialog() {
  editingId.value = null
  editingKeyConfigured.value = false
  editingRowApiKey.value = ""
  dialogForm.name = ""
  dialogForm.modelType = "local"
  dialogForm.url = ""
  dialogForm.apiKey = ""
  dialogForm.modelName = ""
  dialogTestResult.value = null
  dialogModelOptions.value = []
  dialogVisible.value = true
}

/**
 * 【新增 2026-12-08】打开编辑对话框（回填地址/模型名/类型；Key 脱敏不回填明文）
 *
 * <p>Key 脱敏：输入框留空 + 占位提示「已配置（留空保留原值）」，重输才覆盖；
 * 留空时测试连通/拉模型列表使用该配置自身的 Key（editingRowApiKey），不用库里其他旧配置。</p>
 *
 * @author niezhuangzhuang
 */
function openEditDialog(row: ModelConfig) {
  editingId.value = row.id
  editingKeyConfigured.value = !!row.apiKey
  editingRowApiKey.value = row.apiKey || ""
  dialogForm.name = row.name
  // model_type 反向映射：ollama=本地模型，其余（openai/dashscope 等）=网络 API；无类型时按有无地址判断
  dialogForm.modelType = row.modelType ? (row.modelType === "ollama" ? "local" : "network") : (row.url ? "network" : "local")
  dialogForm.url = row.url || ""
  dialogForm.apiKey = ""
  dialogForm.modelName = row.modelName
  dialogTestResult.value = null
  dialogModelOptions.value = []
  dialogVisible.value = true
}

/** 对话框测试连通实际使用的 Key：当前输入优先，编辑留空回退该配置自身 Key */
function effectiveDialogApiKey(): string | undefined {
  return dialogForm.apiKey || editingRowApiKey.value || undefined
}

/**
 * 【新增 2026-12-08】对话框内测试连通：用当前表单输入的地址/Key 实时调用（无状态）
 *
 * <p>修复问题 2：不再读库里旧配置（tb_system_setting），返回的模型列表对应用户填的 API。
 * 测试成功后自动加载该地址的模型列表供「模型名称」下拉选择。</p>
 *
 * @author niezhuangzhuang
 */
async function handleDialogTest() {
  if (!dialogForm.url.trim()) {
    ElMessage.warning("请先填写请求地址")
    return
  }
  dialogTesting.value = true
  dialogTestResult.value = null
  try {
    const res = await testModelApi({
      baseUrl: dialogForm.url.trim(),
      apiKey: effectiveDialogApiKey(),
    })
    dialogTestResult.value = res.data
    if (res.data?.success) {
      await loadDialogModels()
    }
  } catch (e: any) {
    dialogTestResult.value = { success: false, latencyMs: 0, modelCount: 0, message: e?.message || "测试请求失败", errorType: "NETWORK_ERROR" }
  } finally {
    dialogTesting.value = false
  }
}

/**
 * 【新增 2026-12-08】用当前表单输入的地址/Key 拉取模型列表（显式传参，不读旧配置）
 *
 * @author niezhuangzhuang
 */
async function loadDialogModels() {
  dialogModelsLoading.value = true
  try {
    const res = await getModelApiModels({
      baseUrl: dialogForm.url.trim(),
      apiKey: effectiveDialogApiKey(),
    })
    if (res.code === 0) {
      dialogModelOptions.value = res.data || []
    } else {
      ElMessage.warning(res.message || "模型列表加载失败")
    }
  } catch {
    ElMessage.warning("模型列表加载失败（地址不可达或服务异常）")
  } finally {
    dialogModelsLoading.value = false
  }
}

/**
 * 从后端 MySQL 加载模型配置
 *
 * <p>优先从后端 API 加载，后端不可用时降级到本地 SQLite，
 * 最后降级到 appStore（localStorage）。</p>
 */
async function loadModelConfigs() {
  try {
    const userId = localStorage.getItem("userId")
    const params = new URLSearchParams()
    if (userId) params.set("userId", userId)
    const res = await fetch(`/api/v1/model/config?${params}`)
    if (res.ok) {
      const data = await res.json()
      // 转换为前端 ModelConfig 格式
      // 【修复 2026-12-08】映射带上 modelType（编辑对话框回填模型类型需要）
      // 原代码：映射丢弃 modelType，编辑时无法区分本地/网络 API。
      // @author niezhuangzhuang
      const loaded: ModelConfig[] = data.map((d: any) => ({
        id: d.id,
        name: d.configName,
        url: d.baseUrl || "",
        apiKey: d.apiKey || "",
        modelName: d.modelName,
        modelType: d.modelType,
      }))
      configs.value = loaded
      appStore.setModelConfigs(loaded)
      // 同时备份到本地 SQLite
      saveLocalConfigs(loaded).catch(() => {})
      return
    }
  } catch {
    // 后端不可用 → 尝试从本地 SQLite 加载
  }
  try {
    const local = await loadLocalConfigs()
    if (local.length > 0) {
      configs.value = local
      appStore.setModelConfigs(local)
      return
    }
  } catch {
    // SQLite 加载失败，使用 appStore 中的数据
  }
  configs.value = appStore.modelConfigs || []
}

/**
 * 【重写 2026-12-08】保存模型配置（新增/编辑统一入口）
 *
 * <p>原代码：async function handleAddConfig() —— 仅新增（POST /api/v1/model/config，
 *           modelType 写死 "openai"），保存后仅本地 push，无编辑、无列表刷新。</p>
 * <p>问题：网络 API 配置另存 tb_system_setting 导致列表看不到（问题 3）；编辑缺失。</p>
 * <p>修复：新增 POST、编辑 PUT /api/v1/model/config/{id}，统一存 tb_model_config；
 *    编辑时 Key 留空 = 保留原值（不传 apiKey 字段，后端 updateById 跳过 null 列）；
 *    modelType 按对话框映射（local→ollama / network→openai）；
 *    后端保存成功后立即 loadModelConfigs() 刷新，列表立即可见。</p>
 *
 * @author niezhuangzhuang
 */
async function handleSubmitConfig() {
  if (!dialogFormRef.value) return
  const valid = await dialogFormRef.value.validate().catch(() => false)
  if (!valid) return

  dialogLoading.value = true
  try {
    const payload: Record<string, unknown> = {
      configName: dialogForm.name,
      modelType: dialogForm.modelType === "local" ? "ollama" : "openai",
      modelName: dialogForm.modelName,
      baseUrl: dialogForm.url,
      temperature: 0.7,
      maxTokens: 4096,
    }
    // 编辑时 Key 留空 = 保留原值：不传 apiKey 字段（JSON 序列化丢弃 undefined，
    // 后端反序列化为 null，MyBatis-Plus updateById 跳过 null 列，不会清空旧 Key）
    if (!(editingId.value !== null && !dialogForm.apiKey)) {
      payload.apiKey = dialogForm.apiKey
    }
    let backendSaved = false
    let savedId: number | null = editingId.value
    try {
      const res = editingId.value !== null
        ? await fetch(`/api/v1/model/config/${editingId.value}`, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(payload),
          })
        : await fetch("/api/v1/model/config", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(payload),
          })
      if (res.ok) {
        const saved = await res.json()
        if (saved?.id) savedId = saved.id
        backendSaved = true
      }
    } catch {
      // 后端不可用，降级为仅本地保存
    }
    if (backendSaved) {
      // 修复问题 3：保存后立即从后端刷新列表（tb_model_config），新配置立即可见
      await loadModelConfigs()
    } else {
      const localConfig: ModelConfig = {
        id: savedId ?? Date.now(),
        name: dialogForm.name,
        url: dialogForm.url,
        apiKey: dialogForm.apiKey || editingRowApiKey.value || "",
        modelName: dialogForm.modelName,
        modelType: dialogForm.modelType === "local" ? "ollama" : "openai",
      }
      if (editingId.value !== null) {
        configs.value = configs.value.map((c) => (c.id === editingId.value ? localConfig : c))
      } else {
        configs.value.push(localConfig)
      }
      appStore.setModelConfigs(configs.value)
      saveLocalConfigs(configs.value).catch(() => {})
    }
    ElMessage.success(editingId.value !== null ? "模型配置已更新" : "模型配置新增成功")
    dialogVisible.value = false
  } finally {
    dialogLoading.value = false
  }
}

/**
 * 删除模型配置
 *
 * <p>先通过后端 API 删除，成功后更新本地状态。
 * 后端不可用则仅本地删除。</p>
 */
async function handleDeleteConfig(id: number) {
  ElMessageBox.confirm("确定删除该模型配置吗？", "提示", {
    confirmButtonText: "确定",
    cancelButtonText: "取消",
    type: "warning",
  })
    .then(async () => {
      try {
        await fetch(`/api/v1/model/config/${id}`, { method: "DELETE" })
      } catch {
        // 后端不可用，仅本地删除
      }
      configs.value = configs.value.filter((c) => c.id !== id)
      appStore.setModelConfigs(configs.value)
      saveLocalConfigs(configs.value).catch(() => {})
      ElMessage.success("配置已删除")
    })
    .catch(() => {})
}

onMounted(() => {
  if (appStore.bgColor) {
    document.documentElement.style.setProperty("--bg-color", appStore.bgColor)
  }
  // 优先从 SQLite 加载 Ollama 地址
  loadSettings("ollamaUrl").then(v => {
    if (v && !form.ollamaUrl) form.ollamaUrl = v
  }).catch(() => {})
  // 加载模型配置：后端 MySQL → 本地 SQLite → localStorage 三级降级
  loadModelConfigs()
  // 【移除 2026-12-08】loadModelApiSetting() 已删除——独立「模型网络 API」区块合并进
  // 「模型配置管理」对话框，配置统一存 tb_model_config，不再读写 tb_system_setting。
  // @author niezhuangzhuang
})
</script>

<style scoped lang="less">
.settings-container {
  display: flex;
  justify-content: center;
  padding: 24px;
  height: 100%;
  box-sizing: border-box;
}

.settings-card {
  width: 100%;
  max-width: 800px;
  background: #fff;
  border-radius: 12px;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.1);
  padding: 24px 32px;
  align-self: flex-start;
  overflow-y: auto;
}

.settings-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;

  h2 {
    font-size: 20px;
    color: #303133;
    font-weight: 600;
  }
}

.settings-form {
  max-width: 560px;
}

.form-hint {
  font-size: 13px;
  color: #909399;
  margin-left: 8px;
}

.config-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;

  .config-count {
    font-size: 14px;
    color: #909399;
  }
}

/* 【调整 2026-12-08】测试连通结果内联展示（成功绿 / 失败红）——现用于「模型配置管理」
   新增/编辑对话框（网络 API 能力已并入，独立「模型网络 API」区块已移除）。@author niezhuangzhuang */
.test-ok {
  font-size: 13px;
  color: #67c23a;
  margin-left: 12px;
}

.test-fail {
  font-size: 13px;
  color: #f56c6c;
  margin-left: 12px;
}
</style>
