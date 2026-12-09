import service from "@/http"
import { LlmWikiApi } from "./common"

/* ---------------- 类型（字段名以实测响应为准） ---------------- */

export interface WikiHealth {
  status?: string
  embedding_ready?: boolean
  spaces?: number
  chroma_ready?: boolean
  formats?: string[]
}

export interface WikiSpace {
  name: string
  types?: string[]
  collection_name?: string
  page_count?: number
  created_at?: string
}

export interface WikiPage {
  path: string
  title?: string
  type?: string
  tags?: string[]
  content?: string
  content_hash?: string
  status?: string
  chunk_count?: number
  updated_at?: string
}

/** 列表项：后端 list 会剔除 content_hash，且不含 content */
export type WikiPageBrief = Omit<WikiPage, "content_hash" | "content">

export interface WikiSearchHit {
  path: string
  title?: string
  type?: string
  tags?: string[]
  content?: string
  score?: number
  /** 形如 vector / bm25 / vector+bm25 */
  hit_channels?: string
}

export interface WikiSyncResult {
  space?: string
  added?: string[]
  updated?: string[]
  deleted?: string[]
  skipped?: number
  errors?: string[]
  skipped_extensions?: string[]
}

export interface WikiUploadResult {
  path?: string
  content_hash?: string
  chunk_count?: number
  created?: boolean
}

/** 异步任务（sync / upload 共用） */
export interface WikiTask {
  task_id: string
  kind?: string
  space?: string
  status?: "running" | "completed" | "error" | string
  created_at?: string
  finished_at?: string
  error?: string
  result?: WikiSyncResult | WikiUploadResult | null
}

export interface WikiSearchRequest {
  query: string
  top_k?: number
  filters?: Record<string, string> | null
}

/* ---------------- 端点封装 ---------------- */

const fill = (tpl: string, vars: Record<string, string>) =>
  Object.entries(vars).reduce((s, [k, v]) => s.replace(`{${k}}`, encodeURIComponent(v)), tpl)

/** 页 path 是相对路径，可能含斜杠与中文：按段编码后再拼，不能整体编码掉斜杠 */
export function encodeWikiPath(path: string): string {
  return (path ?? "")
    .split("/")
    .filter((s) => s.length > 0)
    .map(encodeURIComponent)
    .join("/")
}

const pageUrl = (space: string, path: string) =>
  fill(LlmWikiApi.Pages, { space }) + "/" + encodeWikiPath(path)

export function wikiHealth(): Promise<{ code: number; data: WikiHealth }> {
  return service.get(LlmWikiApi.Health)
}

export function listSpaces(): Promise<{ code: number; data: WikiSpace[] }> {
  return service.get(LlmWikiApi.Spaces)
}

export function createSpace(body: { name: string; types?: string[] }): Promise<{ code: number; data: WikiSpace }> {
  return service.post(LlmWikiApi.Spaces, body)
}

export function deleteSpace(name: string): Promise<{ code: number; data: unknown }> {
  return service.delete(fill(LlmWikiApi.Space, { name }))
}

export function listPages(space: string, type?: string): Promise<{ code: number; data: WikiPageBrief[] }> {
  return service.get(fill(LlmWikiApi.Pages, { space }), { params: type ? { type } : {} })
}

export function getPage(space: string, path: string): Promise<{ code: number; data: WikiPage }> {
  return service.get(pageUrl(space, path))
}

export function createPage(
  space: string,
  body: { path: string; content: string },
): Promise<{ code: number; data: WikiPage }> {
  return service.post(fill(LlmWikiApi.Pages, { space }), body)
}

export function updatePage(
  space: string,
  path: string,
  body: { path: string; content: string },
): Promise<{ code: number; data: unknown }> {
  return service.put(pageUrl(space, path), body)
}

export function deletePage(space: string, path: string): Promise<{ code: number; data: unknown }> {
  return service.delete(pageUrl(space, path))
}

export function syncPages(space: string): Promise<{ code: number; data: WikiTask }> {
  return service.post(fill(LlmWikiApi.Sync, { space }))
}

/** 多格式导入；subdir 可空；overwrite=true 覆盖同名页 */
export function uploadPage(
  space: string,
  file: File,
  opts: { subdir?: string; overwrite?: boolean } = {},
): Promise<{ code: number; data: WikiTask }> {
  const fd = new FormData()
  fd.append("file", file)
  fd.append("overwrite", String(!!opts.overwrite))
  fd.append("subdir", opts.subdir ?? "")
  // Content-Type 必须是 null，不是 MIME 字符串：实例默认头是 application/json，
  // axios 的 transformRequest 见到 JSON Content-Type 就会把 FormData 转成 JSON 字符串；
  // 而写死 multipart/form-data 又不带 boundary，Spring 解析 multipart 会 400。
  // null 会被 AxiosHeaders 保留为空值并最终不发出该头，交给浏览器 XHR 自己补 boundary。
  return service.post(fill(LlmWikiApi.Upload, { space }), fd, {
    headers: { "Content-Type": null },
  })
}

export function getTask(taskId: string): Promise<{ code: number; data: WikiTask }> {
  return service.get(fill(LlmWikiApi.Task, { taskId }))
}

export function searchPages(
  space: string,
  body: WikiSearchRequest,
): Promise<{ code: number; data: WikiSearchHit[] }> {
  return service.post(fill(LlmWikiApi.Search, { space }), body)
}
