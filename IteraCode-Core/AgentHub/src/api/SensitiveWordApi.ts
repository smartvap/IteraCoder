import service from "@/http"

export interface SensitiveWord {
  id?: number
  word: string
  category?: string
  level?: string
  enabled?: number
  createTime?: string
  updateTime?: string
}

export interface SensitiveWordPage {
  records: SensitiveWord[]
  total: number
  size: number
  current: number
}

/** 分页查询 */
export function getSensitiveWordList(params: {
  pageNum: number; pageSize: number; keyword?: string; category?: string
}): Promise<{ code: number; data: SensitiveWordPage }> {
  return service.get("/sensitive-word/page", { params })
}

/** 新增 */
export function addSensitiveWord(data: SensitiveWord): Promise<{ code: number; data: string }> {
  return service.post("/sensitive-word", data)
}

/** 修改 */
export function updateSensitiveWord(data: SensitiveWord): Promise<{ code: number; data: string }> {
  return service.put("/sensitive-word", data)
}

/** 删除 */
export function deleteSensitiveWord(id: number): Promise<{ code: number; data: string }> {
  return service.delete("/sensitive-word/" + id)
}

/** 批量删除 */
export function batchDeleteSensitiveWords(ids: number[]): Promise<{ code: number; data: string }> {
  return service.delete("/sensitive-word/batch", { data: ids })
}

/** 检查文本 */
export function checkSensitiveWords(text: string): Promise<{ code: number; data: { safe: boolean; words: string[] } }> {
  return service.post("/sensitive-word/check", { text })
}
