import service from "@/http"

/**
 * 模型网络 API 测试连通/模型列表封装（供「模型配置管理」新增/编辑对话框使用）
 *
 * <p>【调整 2026-12-08】合并重复模块：独立「模型网络 API」区块已移除，其配置存取接口
 * （getModelApiSetting/saveModelApiSetting，读写 tb_system_setting）一并删除；
 * 配置统一存 tb_model_config（/api/v1/model/config）。本文件只保留两个无状态接口：
 * 显式传 baseUrl/apiKey，用当前表单输入实时调用，不依赖库中旧配置。</p>
 *
 * <p>原代码：含 getModelApiSetting/saveModelApiSetting（存取 tb_system_setting）。
 * 问题：与已有「模型配置管理」功能重复，且保存后模型配置管理列表（读 tb_model_config）看不到。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */

/** 连通性测试结果 */
export interface ModelApiTestResult {
  success: boolean
  latencyMs: number
  modelCount: number
  message: string
  errorType: string
}

/** 测试连通（显式传当前输入的地址/Key，不落库；超时 10s） */
export function testModelApi(data?: { baseUrl?: string; apiKey?: string }): Promise<{ code: number; data: ModelApiTestResult; message: string }> {
  return service.post("/system/model-api/test", data || {})
}

/**
 * 【修复 2026-12-08】拉取可用模型列表改为显式传参
 * 原代码：getModelApiModels() 无参数，后端固定读 tb_system_setting 已存配置。
 * 问题：测试连通用当前输入、模型列表却用旧配置，下拉显示的是旧 API 的模型。
 * 修复：显式传 baseUrl/apiKey（当前表单输入），后端用传入值实时拉取。
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
export function getModelApiModels(params?: { baseUrl?: string; apiKey?: string }): Promise<{ code: number; data: string[]; message: string }> {
  return service.get("/system/model-api/models", { params })
}
