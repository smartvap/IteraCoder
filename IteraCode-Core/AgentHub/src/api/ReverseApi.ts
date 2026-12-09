/**
 * 逆向工程 API。
 * <p>后端 B-06 完成后把 {@link USE_MOCK} 置为 false 即可切换到真实接口，
 * 页面与组件无需改动（本文件统一把 BaseResponse.data 取出来返回）。</p>
 */
import service from "@/http";
import { getBaseUrl } from "@/http/config";
import { mockReverse } from "./mockReverse";
import type {
  PageResult,
  ReverseArtifact,
  ReverseClassInfo,
  ReverseJob,
  ReverseJobCreatePayload,
  ReverseJobQuery,
  ReverseModelInfo,
  ReverseReceipt,
  ReverseToolCall,
  SourceBrowseResult,
  SourceTreeNode,
  SourceViewResult,
} from "./reverseTypes";

/**
 * 【切换 2026-11-24】USE_MOCK 置为 false，接入真实后端接口。
 * 原代码：export const USE_MOCK = true;（注释：后端作业接口未就绪前使用 mock）
 * 决策背景：后端 B-06（agent-hub-reverse，14 个端点，前缀 /api/v1/reverse）已交付并验收，
 *          ordergate 样本数据已灌入 tb_reverse_* 表（job=1/class=688/edge=1056/artifact=4），
 *          接口契约以 agent-hub/agent-hub-reverse/API.md 为准。
 * 更新时间：2026-11-24
 */
export const USE_MOCK = false;

/**
 * 【修复 2026-11-24】API 路径双前缀 bug
 * 原代码：const api = "/api/v1/reverse";
 * 问题：axios 实例 baseURL 已含 "/api/v1"（src/http/config.ts），拼接后实际请求
 *       变为 /api/v1/api/v1/reverse/**，USE_MOCK=false 时全部接口 404。
 *       项目惯例为不带前缀（见 src/api/common.ts）。
 * 修复：改为 "/reverse"，downloadArtifact() 与全部接口方法共用本常量，一并修复。
 */
const api = "/reverse";

/**
 * 后端统一返回 BaseResponse{code,data}，此处剥壳。
 * 【修复 2026-11-24】code!=0 时抛错，不再把 null data 透传给调用方
 * 原代码：
 *   function unwrap<T>(res: any): T {
 *     if (res && typeof res === "object" && "data" in res) return res.data as T;
 *     return res as T;
 *   }
 * 问题：业务失败（如 sourcePath 不在白名单）时后端经异常处理器返回 HTTP 200 +
 *       BaseResponse{code!=0, data=null}，原实现取 .data 得 null 继续返回，
 *       调用方读 job.jobNo 直接崩溃：Cannot read properties of null (reading 'jobNo')，
 *       且后端真实错误信息（msg/message）被丢弃，用户看不到失败原因。
 * 修复：code 字段存在且 !=0 时 throw Error(后端 msg/message)，handleCreate 的 catch
 *       即可显示真实错误；成功路径剥壳行为不变。
 * 更新时间：2026-11-24
 */
function unwrap<T>(res: any): T {
  if (res && typeof res === "object" && "code" in res && res.code !== 0) {
    // server BaseResponse 字段为 message，reverse 模块 ApiResponse 字段为 msg，两者兼容
    throw new Error(res.msg || res.message || `请求失败(code=${res.code})`);
  }
  if (res && typeof res === "object" && "data" in res) return res.data as T;
  return res as T;
}

export const reverseApi = {
  /**
   * 【适配 2026-11-24】listJobs 空参数剔除
   * 原代码：直接把 query 透传给 axios params。
   * 问题：页面初始 status 为 ""，透传后请求 /jobs?status=，后端按 API.md #1 对 status
   *       做精确匹配，空串匹配不到任何作业，列表恒为空。
   * 修正：剔除值为 undefined/"" 的参数后再传，字段名（name/status/pageNum/pageSize）
   *       与 API.md #1 一致，无需改名。
   * 更新时间：2026-11-24
   */
  async listJobs(query: ReverseJobQuery): Promise<PageResult<ReverseJob>> {
    if (USE_MOCK) return mockReverse.listJobs(query);
    const params = Object.fromEntries(Object.entries(query).filter(([, v]) => v !== undefined && v !== ""));
    const res = await service.get(`${api}/jobs`, { params });
    return unwrap<PageResult<ReverseJob>>(res);
  },

  async getJob(id: number): Promise<ReverseJob> {
    if (USE_MOCK) return mockReverse.getJob(id);
    const res = await service.get(`${api}/jobs/${id}`);
    return unwrap<ReverseJob>(res);
  },

  /**
   * 【适配 2026-11-24】createJob 返回类型改为作业数组
   * 原代码：async createJob(payload): Promise<ReverseJob>（单条）。
   * 差异：后端 create 已支持勾选包/目录包数超 batch-size 自动分批，返回 List<ReverseJob>，
   *       单条场景也是数组；调用方 handleCreate 遍历数组提示"已提交 N 个作业"。
   * 更新时间：2026-11-24
   */
  async createJob(payload: ReverseJobCreatePayload): Promise<ReverseJob[]> {
    if (USE_MOCK) return [await mockReverse.createJob(payload)];
    const res = await service.post(`${api}/jobs`, payload);
    return unwrap<ReverseJob[]>(res);
  },

  /**
   * 【新增 2026-11-24】浏览来源目录（创建对话框"浏览"按钮数据源）。
   * 功能：path 空 → 列本地盘符（File.listRoots()，如 C:\、D:\）；path 非空 → 列子目录与包文件。
   * 【改造 2026-11-24】白名单限制已去掉（用户拍板本地任意目录，2026-11-24）。
   * 原代码：无此方法（此前前端只能手输来源路径）。
   * 更新时间：2026-11-24
   */
  async browseSource(path?: string): Promise<SourceBrowseResult> {
    const res = await service.get(`${api}/source/browse`, { params: path ? { path } : {} });
    return unwrap<SourceBrowseResult>(res);
  },

  /**
   * 【新增 2026-11-24】列出可选对话模型（问答页模型下拉数据源）。
   * 功能：GET /reverse/models，返回已注册对话模型列表（含 primary 标记与本地 Ollama
   * 实际可用性 available；本地未拉取的模型 available=false，前端应禁用该选项）。
   * 原代码：无此方法（此前问答固定 primary 模型）。
   * 更新时间：2026-11-24
   */
  async listModels(): Promise<ReverseModelInfo[]> {
    const res = await service.get(`${api}/models`);
    return unwrap<ReverseModelInfo[]>(res);
  },

  async cancelJob(id: number): Promise<void> {
    if (USE_MOCK) return mockReverse.cancelJob(id);
    await service.post(`${api}/jobs/${id}/cancel`);
  },

  /**
   * 【适配 2026-11-24】rerunJob 返回类型对齐 API.md
   * 原代码：Promise<ReverseJob>（沿用 mock 签名）。
   * 差异：API.md #5 rerun 响应为 ApiResponse<Void>（仅置回 QUEUED，不回传作业体），
   *       unwrap 后 data 为 null，原签名会误导调用方以为拿到最新作业。
   * 修正：改为 Promise<void>；两处调用方（列表页/详情页）均只 await 不用返回值，无需改页面。
   * 更新时间：2026-11-24
   */
  async rerunJob(id: number): Promise<void> {
    if (USE_MOCK) { await mockReverse.rerunJob(id); return; }
    await service.post(`${api}/jobs/${id}/rerun`);
  },

  /**
   * 【新增 2026-12-01】删除历史作业（不可恢复，级联删除全部关联数据并清理工作目录）。
   * 功能：DELETE /reverse/jobs/{id}；后端事务内删除 tb_reverse_* 全部关联表数据，
   *       事务提交后清理 workDir 磁盘目录；作业不存在返回 code=500「作业不存在: {id}」，
   *       unwrap 抛出后由调用方（列表页 handleDelete）ElMessage.error 展示后端错误信息。
   * 新增原因：原代码无此方法（此前历史作业只能取消/重跑，无法从列表清理）。
   * 注：mock 数据为内存静态列表无删除语义，USE_MOCK 已固定 false，直接真实请求。
   * @author niezhuangzhuang
   * 更新时间 2026-12-01
   */
  async deleteJob(id: number): Promise<void> {
    await service.delete(`${api}/jobs/${id}`);
  },

  async getReceipts(jobId: number): Promise<ReverseReceipt[]> {
    if (USE_MOCK) return mockReverse.getReceipts(jobId);
    const res = await service.get(`${api}/jobs/${jobId}/receipts`);
    return unwrap<ReverseReceipt[]>(res);
  },

  async getArtifacts(jobId: number): Promise<ReverseArtifact[]> {
    if (USE_MOCK) return mockReverse.getArtifacts(jobId);
    const res = await service.get(`${api}/jobs/${jobId}/artifacts`);
    return unwrap<ReverseArtifact[]>(res);
  },

  /**
   * 【适配 2026-11-24】getLogs 响应结构对齐 API.md
   * 原代码：unwrap<string[]>(res)，把响应体直接当字符串数组。
   * 差异：API.md #8 响应为 JobLogResponse{errorMsg, lines}，日志行在 lines 字段。
   * 修正：取 res.lines（缺省返回空数组）；调用方签名 Promise<string[]> 不变，页面无需改动。
   * 更新时间：2026-11-24
   */
  async getLogs(jobId: number, tail = 20): Promise<string[]> {
    if (USE_MOCK) return mockReverse.getLogs(jobId, tail);
    const res = await service.get(`${api}/jobs/${jobId}/logs`, { params: { tail } });
    return unwrap<{ lines?: string[] }>(res)?.lines || [];
  },

  async searchClasses(jobId: number, kw: string, limit = 20): Promise<ReverseClassInfo[]> {
    if (USE_MOCK) return mockReverse.searchClasses(jobId, kw, limit);
    const res = await service.get(`${api}/jobs/${jobId}/classes`, { params: { kw, limit } });
    return unwrap<ReverseClassInfo[]>(res);
  },

  /**
   * 【新增 2026-12-01】在线查看反编译源码：GET /reverse/jobs/{jobId}/source?path=&startLine=&endLine=。
   * path 为类索引返回的 filePath（相对作业 workDir/src-decompiled）；后端 normalize+startsWith
   * 校验防路径逃逸，约 1MB/5000 行截断并标记 truncated；行内容不含行号，前端按 startLine 基准编号。
   * 原代码：无此方法（此前类检索仅展示行号区间，无法查看源码内容）。
   * 注：mock 数据为内存静态列表无源码文件，USE_MOCK 已固定 false，直接真实请求。
   * @author niezhuangzhuang
   * 更新时间 2026-12-01
   */
  async viewSource(jobId: number, path: string, startLine?: number, endLine?: number): Promise<SourceViewResult> {
    const res = await service.get(`${api}/jobs/${jobId}/source`, {
      params: { path, startLine, endLine },
    });
    return unwrap<SourceViewResult>(res);
  },

  /**
   * 【新增 2026-12-01】反编译源码目录树：GET /reverse/jobs/{jobId}/source/tree。
   * 返回嵌套树（仅目录+.java，节点含 name/path/dir/children，一次性整树返回），
   * 详情页「项目模块」el-tree 数据源；叶子 path 可直接传 viewSource 查看源码。
   * 旧作业无 src-decompiled/为空时后端返回 code=404，unwrap 抛错由调用方显示
   * 「该作业无源码数据，重跑后可用」空态。
   * 原代码：无此方法（此前源码仅能通过类检索行号区间查看）。
   * @author niezhuangzhuang
   * 更新时间 2026-12-01
   */
  async getSourceTree(jobId: number): Promise<SourceTreeNode> {
    const res = await service.get(`${api}/jobs/${jobId}/source/tree`);
    return unwrap<SourceTreeNode>(res);
  },

  /**
   * 【新增 2026-12-01】反编译源码包下载地址：GET /reverse/jobs/{jobId}/source/download（zip 文件流）。
   * 返回裸 URL 供 window.open 直接下载（本部署 jwt.enabled=false 免登录，裸请求无需 Authorization；
   * 若后续开启登录模式需改回 axios blob 取流方案，参照 downloadArtifact）。
   * 【吸取 getPreviewUrl 修复教训】裸 URL 不能用 axios 相对前缀 /reverse，必须 getBaseUrl() 补全：
   * web 模式=/api/v1（经 8088 vite proxy 转发 8980），Electron 打包=http://localhost:8988/api/v1。
   * 原代码：无此方法。
   * @author niezhuangzhuang
   * 更新时间 2026-12-01
   */
  getSourceZipUrl(jobId: number): string {
    return `${getBaseUrl()}${api}/jobs/${jobId}/source/download`;
  },

  async getToolCalls(jobId: number): Promise<ReverseToolCall[]> {
    if (USE_MOCK) return mockReverse.getToolCalls(jobId);
    const res = await service.get(`${api}/jobs/${jobId}/tool-calls`);
    return unwrap<ReverseToolCall[]>(res);
  },

  /**
   * 【适配 2026-11-24】getPreviewUrl 改为真实 token 流程
   * 原 mock 实现：直接返回 ""（或 demo 静态路径），不与后端交互。
   * 真实契约（API.md #12/#13）：
   *   1) POST /artifacts/{id}/preview-token → ApiResponse.data = { token }（UUID，5 分钟有效）；
   *   2) 预览地址 = GET /artifacts/preview/{token}（相对路径，经 vite proxy 转发到 8980）。
   *   该地址供 iframe/<img> 裸请求使用，token 即凭证，无需 Authorization header。
   * 更新时间：2026-11-24
   *
   * 【修复 2026-12-01】点击「查看结构图/预览」新窗口跳登录页
   * 原代码：return token ? `${api}/artifacts/preview/${token}` : "";（api = "/reverse"）
   * 问题：api 是给 axios 用的相对路径，靠 service 实例 baseURL（/api/v1）补全才能拼出
   *       /api/v1/reverse/**；而本方法返回值直接交给 window.open/iframe 的裸 URL 使用，
   *       没有 axios baseURL 参与，实际打开的是 /reverse/artifacts/preview/{token}。
   *       vite proxy 只转发 /api 开头路径 → /reverse/... 落到 dev server SPA fallback
   *       返回 index.html → 新窗口加载前端应用，hash 路由（createWebHashHistory）无匹配
   *       兜底跳 /login，表现为「点预览跳登录页」（后端与 preview-token 链路均正常）。
   * 修复：用 getBaseUrl() 补全前缀——web 模式=/api/v1（经 8088 vite proxy 转发 8980），
   *       Electron 打包=http://localhost:8988/api/v1（绝对地址，避免相对路径失效），
   *       preview-token POST 请求与裸 URL 前缀从此一致。
   * @author niezhuangzhuang
   * 更新时间 2026-12-01
   */
  async getPreviewUrl(artifactId: number): Promise<string> {
    if (USE_MOCK) return mockReverse.getPreviewUrl(artifactId);
    const res = await service.post(`${api}/artifacts/${artifactId}/preview-token`);
    const token = unwrap<{ token: string }>(res)?.token || "";
    return token ? `${getBaseUrl()}${api}/artifacts/preview/${token}` : "";
  },

  /**
   * 【修复 2026-11-24】downloadUrl 改方案 B：axios blob 取流下载
   * 原代码：
   *   downloadUrl(artifactId: number): string {
   *     return `${api}/artifacts/${artifactId}/download`;
   *   }
   * 问题：返回 URL 字符串供浏览器 <a> 裸请求直接下载，但裸请求不带 axios 拦截器
   *       加的 Authorization header，USE_MOCK=false 时后端校验 token 会 401，下载失败。
   * 方案 B（用户已拍板）：前端 axios 取流（自动携带凭证）+ blob 触发保存，后端零改动。
   * 注意：响应拦截器 return res.data 已剥壳，blob 模式下返回值即 Blob，不要再 unwrap。
   *       文件名 fallback 用 artifact-{id}；后端 B-06 实现 Content-Disposition 后可升级，
   *       届时需调整响应拦截器透传 headers 以读取真实文件名。
   * 更新时间：2026-11-24
   */
  async downloadArtifact(artifactId: number, fallbackName?: string): Promise<void> {
    if (USE_MOCK) {
      const { ElMessage } = await import("element-plus");
      ElMessage.warning("mock 模式暂不支持产物下载，接入后端后可用");
      return;
    }
    const blob = (await service.get(`${api}/artifacts/${artifactId}/download`, { responseType: "blob" })) as unknown as Blob;
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url; a.download = fallbackName || `artifact-${artifactId}`; a.click();
    URL.revokeObjectURL(url);
  },

  /**
   * 【适配 2026-11-24】chat 支持指定模型
   * 原代码：async chat(jobId, question)，请求体只带 { jobId, question }，固定主模型。
   * 差异：后端 ChatRequest 新增可选 model 字段（空=主模型；指定模型不可用时服务端
   *       回退主模型并在 content 说明）；返回值新增 model 字段（实际使用模型，前端回显）。
   * 更新时间：2026-11-24
   */
  async chat(
    jobId: number,
    question: string,
    model?: string
  ): Promise<{ content: string; toolCalls: ReverseToolCall[]; insufficientEvidence: boolean; model?: string }> {
    if (USE_MOCK) return mockReverse.chat(jobId, question);
    const res = await service.post(`${api}/chat`, { jobId, question, model: model || undefined });
    return unwrap(res);
  },
};
