/**
 * 逆向工程域类型定义。
 * 字段与后端 docs/reverse-agent/02-落地方案.md 第 6/7 节一致。
 */

export type ReverseStatus = "QUEUED" | "RUNNING" | "DONE" | "FAILED" | "CANCELED";

export type ReverseStage =
  | "EXTRACTING"
  | "DECOMPILING"
  | "INDEXING"
  | "GRAPHING"
  | "VALIDATING"
  | "RENDERING";

export type ArtifactKind =
  | "HTML_ARCHIFY"
  | "HTML_TREE"
  | "HTML_STANDALONE"
  | "JSON_VIEW"
  | "JSON_INDEX"
  | "RECEIPT"
  | "PREVIEW_PNG";

export interface ReverseJob {
  id: number;
  jobNo: string;
  name: string;
  sourceType: "TAR" | "ZIP" | "DIR";
  sourcePath: string;
  status: ReverseStatus;
  stage?: ReverseStage | null;
  progress: number;
  packageCount: number;
  unitCount: number;
  classCount: number;
  methodCount: number;
  edgeCount: number;
  errorMsg?: string | null;
  createdBy?: number;
  createdAt?: string;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export interface ReverseReceipt {
  id?: number;
  jobId?: number;
  stage: ReverseStage;
  status: "PASS" | "WARN" | "FAIL";
  checks?: number;
  errors?: number;
  warnings?: number;
  seconds?: number;
  detailJson?: string;
}

export interface ReverseArtifact {
  id: number;
  jobId: number;
  kind: ArtifactKind;
  bytes: number;
  sha256: string;
  storage: "LOCAL" | "OSS";
  path?: string;
  /** 后端按 kind 计算，前端直接使用 */
  previewable?: boolean;
}

export interface ReverseClassInfo {
  fqn: string;
  name: string;
  pkg: string;
  module: string;
  kind: string;
  methodCount: number;
  filePath?: string;
  startLine?: number;
  endLine?: number;
}

/**
 * 【新增 2026-12-01】反编译源码查看响应（GET /reverse/jobs/{id}/source）。
 * lines 不含行号，第 i 条对应 startLine + i 行；truncated=true 表示被截断
 * （约 1MB 或 5000 行上限）。原代码：无此类型（此前无源码查看功能）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
export interface SourceViewResult {
  path: string;
  totalLines: number;
  startLine: number;
  endLine: number;
  truncated: boolean;
  lines: string[];
}

/**
 * 【新增 2026-12-01】反编译源码目录树节点（GET /reverse/jobs/{id}/source/tree，
 * 详情页「项目模块」el-tree 数据源）。
 * 仅含目录与 .java 文件两类节点；path 为相对 src-decompiled 的路径（/ 分隔，
 * 根节点为 ""），可直接传给 viewSource 查看源码；children 目录在前文件在后、各自按名排序。
 * 原代码：无此类型（此前源码仅能通过类检索行号区间查看）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
export interface SourceTreeNode {
  name: string;
  path: string;
  dir: boolean;
  children: SourceTreeNode[];
}

export interface ReverseToolCall {
  id?: number;
  jobId?: number;
  toolName: string;
  argsJson?: string;
  resultRows?: number;
  elapsedMs?: number;
  createdAt?: string;
}

export interface PageResult<T> {
  records: T[];
  total: number;
}

export interface ReverseJobQuery {
  name?: string;
  status?: ReverseStatus | "";
  /**
   * 【新增 2026-11-24】来源目录前缀筛选（问答页"选择工作目录"匹配该目录作业用）。
   * 后端归一化后按前缀匹配（likeRight），大小写不敏感（MySQL _ci collation）。
   * 原代码：无此字段（此前只能按 name/status 筛选）。
   * 更新时间：2026-11-24
   */
  sourcePath?: string;
  pageNum?: number;
  pageSize?: number;
}

export interface ReverseJobCreatePayload {
  name: string;
  sourceType: "TAR" | "ZIP" | "DIR";
  sourcePath: string;
  /**
   * 【新增 2026-11-24】选中包文件绝对路径列表（浏览选择器勾选文件时传入）。
   * 非空=只逆向选中的包（后端超 batch-size 自动拆多条作业）；空/不传=整目录逆向。
   * 原代码：无此字段（此前只支持整目录/单包路径）。
   * 更新时间：2026-11-24
   */
  packages?: string[];
  authorized: boolean;
  options?: {
    slimPerPackage?: number;
    embedSource?: boolean;
    memoryMb?: number;
    cpu?: number;
  };
}

/**
 * 【新增 2026-11-24】来源目录浏览条目（目录或包文件）。
 * size 为文件字节数，目录条目为 undefined。
 * 更新时间：2026-11-24
 */
export interface SourceBrowseEntry {
  name: string;
  path: string;
  size?: number | null;
}

/**
 * 【新增 2026-11-24】来源目录浏览结果（GET /reverse/source/browse 响应 data）。
 * path 为当前目录；parent 为父目录（盘符根层级为 null，前端据此隐藏"上一级"）；
 * dirs 子目录 / files 包文件（.tar.gz/.tgz/.jar/.war/.zip），均按名排序。
 * 更新时间：2026-11-24
 */
export interface SourceBrowseResult {
  path: string;
  parent: string | null;
  dirs: SourceBrowseEntry[];
  files: SourceBrowseEntry[];
}

export interface ReverseChatMessage {
  role: "user" | "assistant";
  content: string;
  toolCalls?: ReverseToolCall[];
  /** 后端判定：本轮无工具调用却给出结构结论 */
  insufficientEvidence?: boolean;
  /**
   * 【新增 2026-11-24】本轮实际使用的模型名（后端 ReverseChatResult.model 回显）。
   * 原代码：无此字段（此前固定 primary 模型，无需回显）。
   * 更新时间：2026-11-24
   */
  model?: string;
  /**
   * 【新增 2026-12-08】流式渲染中的工具调用进度提示（SSE tool 事件的 toolName，
   * done 后清空）。原代码：无此字段（同步接口无实时工具进度）。
   * @author niezhuangzhuang
   * 更新时间：2026-12-08
   */
  activeTool?: string;
}

/**
 * 【新增 2026-11-24】逆向问答可选模型（GET /reverse/models 响应条目）。
 * name=spring.ai.models[].name；primary=主模型标记；available=本地 Ollama 实际可用性
 * （本地未拉取的模型选了会失败，前端禁用）；sizeBytes=模型文件大小字节（远程模型为 null）。
 * 更新时间：2026-11-24
 */
export interface ReverseModelInfo {
  name: string;
  primary: boolean;
  available: boolean;
  sizeBytes?: number | null;
}

/**
 * 【新增 2026-11-24】来源目录浏览对话框确认回传载荷（SourceBrowserDialog emit confirm）。
 * sourcePath=当前目录绝对路径；packages=勾选包文件列表（仅选目录模式为空数组）。
 * 更新时间：2026-11-24
 */
export interface SourceBrowserConfirmPayload {
  sourcePath: string;
  packages: string[];
}

/**
 * 阶段顺序与中文名（用于时间线与进度）。
 * 【修复 2026-12-01】顺序对齐后端实际执行顺序。
 * 原代码：VALIDATING 排第 5（GRAPHING 与 RENDERING 之间），label「结构化校验」。
 * 问题：后端 VALIDATING 是调 python 前的源路径校验（ReversePipelineRunner.validateSources，
 * 作业一开始执行并预写 PASS 回执），前端却把它排在第 5 位，导致时间线上
 * 「结构化校验」在其他阶段还在跑时就显示已完成，执行顺序与展示顺序错乱。
 * 修复：VALIDATING 移到第 1 位并更名「源路径校验」（与后端实际语义一致），
 * 其余阶段顺序不变（EXTRACTING→DECOMPILING→INDEXING→GRAPHING→RENDERING 为
 * run_pipeline.py 的 [EXTRACT]/[DECOMPILE]/[INDEX]/[EMIT]/[RENDER] 实际推进顺序）。
 * base 仅前端遗留字段（当前无引用），按新顺序保持单调递增。
 * 更新时间 2026-12-01
 */
export const REVERSE_STAGES: { key: ReverseStage; label: string; base: number }[] = [
  { key: "VALIDATING", label: "源路径校验", base: 0 },
  { key: "EXTRACTING", label: "勘察部署包", base: 5 },
  { key: "DECOMPILING", label: "解包与反编译", base: 15 },
  { key: "INDEXING", label: "解析建索引", base: 55 },
  { key: "GRAPHING", label: "构建依赖图", base: 75 },
  { key: "RENDERING", label: "生成结构图", base: 92 },
];

export const STATUS_TEXT: Record<ReverseStatus, string> = {
  QUEUED: "排队中",
  RUNNING: "运行中",
  DONE: "已完成",
  FAILED: "失败",
  CANCELED: "已取消",
};
