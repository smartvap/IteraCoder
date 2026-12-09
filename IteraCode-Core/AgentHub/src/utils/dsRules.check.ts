// 纯逻辑自检：node src/utils/dsRules.check.ts
// 本项目无 test 脚本，禁止引入 vitest，故用 node 直跑
import {
  isEnvRef, hasEmbeddedCredential, isExplicitRejectAll,
  canEnable, matchTable, whitelistModeLabel, stateLabel, stateTag,
} from "./dsRules.ts"

let failed = 0
function eq(actual: unknown, expected: unknown, label: string) {
  const a = JSON.stringify(actual)
  const e = JSON.stringify(expected)
  if (a !== e) {
    failed++
    console.error(`FAIL ${label}\n  actual   = ${a}\n  expected = ${e}`)
  }
}

// --- ${ENV} 引用（BR-002） ---
eq(isEnvRef("${CRM_RO_PWD}"), true, "标准 ENV 引用应通过")
eq(isEnvRef("${A}"), true, "单字符变量名应通过")
eq(isEnvRef("  ${A}  "), true, "前后空白应容忍")
eq(isEnvRef("plain123"), false, "明文密码必须拒绝")
eq(isEnvRef(""), false, "空串必须拒绝")
eq(isEnvRef(undefined), false, "undefined 必须拒绝")
eq(isEnvRef("${A}${B}"), false, "多段拼接必须拒绝")
eq(isEnvRef("${A"), false, "未闭合必须拒绝")
eq(isEnvRef("${1A}"), false, "变量名不能以数字开头")

// --- jdbcUrl 内嵌账密 ---
eq(hasEmbeddedCredential("jdbc:mysql://u:p@host:3306/db"), true, "user:pass@ 应命中")
eq(hasEmbeddedCredential("jdbc:mysql://host:3306/db?user=a&password=b"), true, "query 带 password 应命中")
eq(hasEmbeddedCredential("jdbc:mysql://host:3306/db"), false, "纯净 url 不应命中")

// --- 白名单显式全拒（BR-001 门槛） ---
eq(isExplicitRejectAll({ mode: "ALLOW_ONLY", tables: [] }), true, "ALLOW_ONLY + 空清单 = 显式全拒")
eq(isExplicitRejectAll({ mode: "ALLOW_ONLY", tables: ["T"] }), false, "ALLOW_ONLY + 有清单不拦截")
eq(isExplicitRejectAll({ mode: "ALL" }), false, "ALL 不拦截")
eq(isExplicitRejectAll({ mode: "DENY_ONLY", tables: [] }), false, "DENY_ONLY 空清单=全放行，不拦截")
eq(isExplicitRejectAll(null), false, "未配置白名单不拦截")
eq(isExplicitRejectAll(undefined), false, "undefined 不拦截")

// --- 启用门槛（BR-001） ---
eq(canEnable({ manageState: "ACTIVE" }).ok, false, "ACTIVE 不可再启用")
eq(canEnable({ manageState: "DELETED" }).ok, false, "DELETED 不可启用")
eq(canEnable({ manageState: "DRAFT", readonlyUser: "ro", readonlyPasswordRef: "${P}" }).ok, true, "DRAFT 且条件齐备可启用")
eq(canEnable({ manageState: "DISABLED", readonlyUser: "ro", readonlyPasswordRef: "${P}" }).ok, true, "DISABLED 同样可启用")
eq(canEnable({ manageState: "DRAFT", readonlyUser: "ro" }).ok, false, "缺密码引用不可启用")
eq(canEnable({ manageState: "DRAFT", readonlyUser: "ro", readonlyPasswordRef: "明文" }).ok, false, "密码引用非 ENV 形式不可启用")
eq(
  canEnable({
    manageState: "DRAFT", readonlyUser: "ro", readonlyPasswordRef: "${P}",
    whitelist: { mode: "ALLOW_ONLY", tables: [] },
  }).ok,
  false, "显式全拒白名单不可启用",
)

// --- 通配匹配（与后端 WhitelistRule.matchesAny 语义对齐） ---
eq(matchTable("CRM_*", "crm_user"), true, "通配 + 大小写不敏感")
eq(matchTable("crm_user", "CRM_USER"), true, "精确匹配大小写不敏感")
eq(matchTable("*_LOG", "SYS_LOG"), true, "后缀通配")
eq(matchTable("%_LOG", "SYS_LOG"), true, "% 与 * 等价")
eq(matchTable("CRM_*", "OA_USER"), false, "不命中")
eq(matchTable("`CRM_USER`", "CRM_USER"), true, "反引号应剥离")
eq(matchTable('"CRM_USER"', "CRM_USER"), true, "双引号应剥离")
eq(matchTable("[CRM_USER]", "CRM_USER"), true, "方括号应剥离")
eq(matchTable("A.B*", "A.BX"), true, "中间通配生效")

// --- 模式中文标签 ---
eq(whitelistModeLabel("ALL"), "全部放行", "ALL 标签")
eq(whitelistModeLabel("ALLOW_ONLY"), "仅允许下列表", "ALLOW_ONLY 标签")
eq(whitelistModeLabel("DENY_ONLY"), "仅禁止下列表", "DENY_ONLY 标签")
eq(whitelistModeLabel(null), "未配置（全部可访问）", "未配置标签")

// --- 管理状态中文标签 ---
eq(stateLabel("DRAFT"), "草稿", "DRAFT 标签")
eq(stateLabel("ACTIVE"), "启用", "ACTIVE 标签")
eq(stateLabel("DISABLED"), "停用", "DISABLED 标签")
eq(stateLabel("DELETED"), "已删除", "DELETED 标签")
eq(stateLabel("active"), "启用", "小写应归一化")
eq(stateLabel("ARCHIVED"), "ARCHIVED", "未知值原样返回")
eq(stateLabel(undefined), "未知", "undefined 返回未知")
eq(stateLabel(""), "未知", "空串返回未知")

// --- 管理状态 el-tag type ---
eq(stateTag("ACTIVE"), "success", "ACTIVE → success")
eq(stateTag("DISABLED"), "warning", "DISABLED → warning")
eq(stateTag("DRAFT"), "info", "DRAFT → info")
eq(stateTag("DELETED"), "info", "DELETED → info")
eq(stateTag("ARCHIVED"), "info", "未知值 → info")
eq(stateTag(undefined), "info", "undefined → info")
eq(stateTag(""), "info", "空串 → info")

if (failed > 0) {
  console.error(`\n${failed} 个断言失败`)
  process.exit(1)
}
console.log("OK dsRules 全部断言通过")
