import service from "@/http"
import { DatasourceApi } from "./common"

/* ---------------- 类型（对齐后端 VO / DTO） ---------------- */

export type DbType = "MYSQL" | "ORACLE" | "OCEANBASE_MYSQL" | "OCEANBASE_ORACLE"
export type DsManageState = "DRAFT" | "ACTIVE" | "DISABLED" | "DELETED"
export type SensitivePolicy = "MASK" | "DENY" | "ALLOW_BY_PERMISSION"

/** 对应 dbaccess/model/WhitelistRule */
export interface WhitelistRule {
  tables?: string[]
  columns?: Record<string, string[]>
  mode?: "ALL" | "ALLOW_ONLY" | "DENY_ONLY" | string | null
}

/** 对应 dbaccess/model/ResourceLimits */
export interface ResourceLimits {
  maxRows?: number
  maxSeconds?: number
  sensitivePolicy?: SensitivePolicy
  allowSelectStar?: boolean
}

/** 注册/编辑入参（DsConfigSaveDTO） */
export interface DsConfigSave {
  dsId: string
  dsName: string
  systemCode?: string
  dbType: DbType | string
  jdbcUrl: string
  driverClass?: string
  readonlyUser: string
  readonlyPasswordRef: string
  ownerGroup?: string
  spaceName?: string
  spaceNames?: string[]
  whitelist?: WhitelistRule | null
  limits?: ResourceLimits | null
  remark?: string
  autoCreateSpace?: boolean
  /** 乐观锁版本；编辑时必须回填（冲突 43003） */
  version?: number
}

/** 列表出参（DsConfigVO） */
export interface DsConfig extends Omit<DsConfigSave, "autoCreateSpace"> {
  status?: number
  manageState?: DsManageState | string
  spaceBindState?: string
  spaceBindError?: string
  lastHealthState?: string
  lastHealthTime?: string
  createTime?: string
  updateTime?: string
  whitelistJson?: string
  limitsJson?: string
  spaceNamesJson?: string
}

/** 详情出参（DsConfigDetailVO extends DsConfigVO） */
export interface DsConfigDetail extends DsConfig {
  lastHealth?: HealthCheckResult
}

export interface DbTypeOption {
  dbType: string
  label: string
  providerReady?: boolean
}

export interface HealthCheckResult {
  dsId?: string
  checkType?: string
  checkResult?: string
  connectionOk?: boolean
  dialectIdentified?: string
  readonlyOk?: boolean
  dictionaryOk?: boolean
  whitelistOk?: boolean
  failureItems?: string[]
  errorMessage?: string
  failureCategory?: string
  failureCategoryText?: string
  failureSuggestion?: string
  costMs?: number
  createTime?: string
}

/** 共享该空间的其他数据源（BR-004 N:1） */
export interface DsSpaceShareItem {
  dsId?: string
  dsName?: string
  manageState?: string
}

export interface SpaceOption {
  name: string
  pageCount?: number
  collectionName?: string
  available?: boolean
  boundDs?: string
  boundDsCount?: number
  boundDsList?: DsSpaceShareItem[]
  shareStatus?: string
  reuseRecommended?: boolean
}

export interface SpaceBindResult {
  dsId?: string
  spaceName?: string
  spaceBindState?: string
  created?: boolean
  error?: string
  sharedDsList?: string[]
  sharedDsCount?: number
}

export interface DsStateResult {
  dsId?: string
  manageState?: string
  health?: HealthCheckResult
  warn?: string
}

export interface OpsCrawl {
  taskType?: string
  status?: string
  lastRunTime?: string
  lastResult?: string
}

export interface OpsSummary {
  dsId?: string
  lastCrawl?: OpsCrawl
  pendingReviewCount?: number
  feedbackCount?: number
  /** 非空 = 依赖模块未接入（module-003/004/008），前端必须显式呈现 */
  degradation?: string
}

export interface DsPageQuery {
  page?: number
  pageSize?: number
  manageState?: string
  systemCode?: string
  dbType?: string
  keyword?: string
  spaceName?: string
}

/** 后端 PageResult 只有 total + records */
export interface PageResult<T> {
  total: number
  records: T[]
}

export interface TestConnectionRequest {
  dsId?: string
  dbType?: string
  jdbcUrl?: string
  readonlyUser?: string
  /** 仅测试用的一次性密码（不落库）；走 ${ENV} 引用时留空 */
  passwordForTest?: string
  whitelist?: WhitelistRule | null
  timeoutMs?: number
}

/* ---------------- 端点封装 ---------------- */

const fill = (tpl: string, vars: Record<string, string>) =>
  Object.entries(vars).reduce((s, [k, v]) => s.replace(`{${k}}`, encodeURIComponent(v)), tpl)

export function pageDatasources(query: DsPageQuery): Promise<{ code: number; data: PageResult<DsConfig> }> {
  return service.get(DatasourceApi.Page, { params: query })
}

export function getDatasource(dsId: string): Promise<{ code: number; data: DsConfigDetail }> {
  return service.get(fill(DatasourceApi.Detail, { dsId }))
}

export function registerDatasource(body: DsConfigSave): Promise<{ code: number; data: DsConfig }> {
  return service.post(DatasourceApi.Register, body)
}

export function updateDatasource(dsId: string, body: DsConfigSave): Promise<{ code: number; data: DsConfig }> {
  return service.put(fill(DatasourceApi.Update, { dsId }), body)
}

export function deleteDatasource(dsId: string, remark?: string): Promise<{ code: number; data: unknown }> {
  return service.delete(fill(DatasourceApi.Delete, { dsId }), { params: { remark } })
}

export function enableDatasource(dsId: string, force = false): Promise<{ code: number; data: DsStateResult }> {
  return service.post(fill(DatasourceApi.Enable, { dsId }), null, { params: { force } })
}

export function disableDatasource(dsId: string, remark?: string): Promise<{ code: number; data: DsStateResult }> {
  return service.post(fill(DatasourceApi.Disable, { dsId }), null, { params: { remark } })
}

export function testConnection(body: TestConnectionRequest): Promise<{ code: number; data: HealthCheckResult }> {
  return service.post(DatasourceApi.TestConnection, body)
}

export function healthCheck(dsId: string): Promise<{ code: number; data: HealthCheckResult }> {
  return service.post(fill(DatasourceApi.HealthCheck, { dsId }))
}

export function healthLogs(
  dsId: string,
  query: { page?: number; pageSize?: number; checkType?: string },
): Promise<{ code: number; data: PageResult<HealthCheckResult> }> {
  return service.get(fill(DatasourceApi.HealthLogs, { dsId }), { params: query })
}

export function auditLogs(
  dsId: string,
  query: { page?: number; pageSize?: number; action?: string },
): Promise<{ code: number; data: PageResult<Record<string, unknown>> }> {
  return service.get(fill(DatasourceApi.AuditLogs, { dsId }), { params: query })
}

export function bindSpace(
  dsId: string,
  body: { spaceName: string; autoCreate?: boolean; spaceTypes?: string[] },
): Promise<{ code: number; data: SpaceBindResult }> {
  return service.post(fill(DatasourceApi.SpaceBind, { dsId }), body)
}

export function spaceOptions(): Promise<{ code: number; data: SpaceOption[] }> {
  return service.get(DatasourceApi.SpaceOptions)
}

export function dbTypes(): Promise<{ code: number; data: DbTypeOption[] }> {
  return service.get(DatasourceApi.DbTypes)
}

export function opsSummary(dsId: string): Promise<{ code: number; data: OpsSummary }> {
  return service.get(fill(DatasourceApi.OpsSummary, { dsId }))
}
