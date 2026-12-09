/**
 * 数据源前端纯逻辑规则。
 *
 * 与后端规则一一对应，抽出来是为了：① 前置校验（不满足就别让用户点按钮）；
 * ② 纯函数可被 node 直接跑，无需测试框架（见 dsRules.check.ts）。
 *
 * 对应后端：dbaccess/model/WhitelistRule.java、datasource/service/DsConfigManageService.java
 */

export type WhitelistMode = "ALL" | "ALLOW_ONLY" | "DENY_ONLY"

export interface WhitelistRule {
  tables?: string[]
  columns?: Record<string, string[]>
  mode?: WhitelistMode | string | null
}

export interface EnableCheckInput {
  manageState?: string
  readonlyUser?: string
  readonlyPasswordRef?: string
  whitelist?: WhitelistRule | null
}

/** 是否 ${ENV} 形式的引用（BR-002：密码只收引用，不收明文） */
export function isEnvRef(v: string | undefined | null): boolean {
  if (v == null) return false
  // 必须整体形如 ${NAME}，不允许多段拼接（如 ${A}${B}）或前后其它字符
  return /^\$\{[A-Za-z_][A-Za-z0-9_]*\}$/.test(v.trim())
}

/** jdbcUrl 是否内嵌账密（后端也会拒；前端先拦可少一次往返） */
export function hasEmbeddedCredential(jdbcUrl: string): boolean {
  if (!jdbcUrl) return false
  // 形式一：scheme://user:pass@host
  if (/\/\/[^/@\s]+:[^/@\s]*@/.test(jdbcUrl)) return true
  // 形式二：query 里带 user/password
  return /[?&](user|password|passwd|pwd)=/i.test(jdbcUrl)
}

/**
 * 是否「显式全拒」白名单。
 *
 * 只有 mode=ALLOW_ONLY 且 tables 为空才算——这是有意的 fail-closed 设定，
 * 后端据此拦截启用（BR-001），前端要提前告诉用户。
 */
export function isExplicitRejectAll(w: WhitelistRule | undefined | null): boolean {
  if (!w) return false
  const mode = (w.mode ?? "").toString().trim().toUpperCase()
  if (mode !== "ALLOW_ONLY") return false
  return !w.tables || w.tables.length === 0
}

/** 启用门槛判定（BR-001）。ok=false 时 reason 可直接用于 tooltip */
export function canEnable(ds: EnableCheckInput): { ok: boolean; reason: string } {
  const state = (ds.manageState ?? "").toUpperCase()
  if (state !== "DRAFT" && state !== "DISABLED") {
    return { ok: false, reason: `当前状态「${ds.manageState || "未知"}」不可启用（仅 DRAFT / DISABLED 可启用）` }
  }
  if (!ds.readonlyUser || !ds.readonlyUser.trim()) {
    return { ok: false, reason: "启用前必须先配置只读账号（BR-001）" }
  }
  if (!isEnvRef(ds.readonlyPasswordRef)) {
    return { ok: false, reason: "启用前必须先配置密码引用，且必须是 ${ENV} 形式（BR-001 / BR-002）" }
  }
  if (isExplicitRejectAll(ds.whitelist)) {
    return { ok: false, reason: "已选「仅允许下列表」但表清单为空，启用会被全部拒绝（BR-001）" }
  }
  return { ok: true, reason: "" }
}

/** 归一化表名：剥离成对引号（`x` / "x" / [x]）后转大写，与后端 normalizeTable 一致 */
function normalizeTable(t: string): string {
  let s = (t ?? "").trim()
  if (s.length >= 2) {
    const a = s[0]
    const b = s[s.length - 1]
    if ((a === "`" && b === "`") || (a === '"' && b === '"') || (a === "[" && b === "]")) {
      s = s.slice(1, -1)
    }
  }
  return s.toUpperCase()
}

/** 单条规则是否命中某表：含 * 或 % 时转锚定正则，否则精确比较 */
export function matchTable(rule: string, table: string): boolean {
  const r = normalizeTable(rule)
  const t = normalizeTable(table)
  if (!r || !t) return false
  if (!r.includes("*") && !r.includes("%")) return r === t
  let regex = "^"
  for (const ch of r) {
    if (ch === "*" || ch === "%") regex += ".*"
    else regex += ch.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
  }
  regex += "$"
  return new RegExp(regex).test(t)
}

/** 白名单模式的中文标签（未配置单独一档，等价于「全部可访问」） */
export function whitelistModeLabel(mode: string | undefined | null): string {
  switch ((mode ?? "").toString().trim().toUpperCase()) {
    case "ALL": return "全部放行"
    case "ALLOW_ONLY": return "仅允许下列表"
    case "DENY_ONLY": return "仅禁止下列表"
    default: return "未配置（全部可访问）"
  }
}

/** 管理状态 → 中文标签（DRAFT/ACTIVE/DISABLED/DELETED；未知值原样返回，空值返回「未知」） */
export function stateLabel(s?: string): string {
  const m: Record<string, string> = { DRAFT: "草稿", ACTIVE: "启用", DISABLED: "停用", DELETED: "已删除" }
  return m[(s ?? "").toUpperCase()] || s || "未知"
}

/** 管理状态 → el-tag 的 type（ACTIVE=success / DISABLED=warning / 其余=info） */
export function stateTag(s?: string): "success" | "warning" | "info" {
  switch ((s ?? "").toUpperCase()) {
    case "ACTIVE":
      return "success"
    case "DISABLED":
      return "warning"
    default:
      return "info"
  }
}
