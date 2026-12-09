/**
 * 逆向工程 mock 数据。
 * <p>后端 B-06（作业 API）尚未实现，前端先用本文件跑通交互；
 * 后端就绪后把 {@code ReverseApi.ts} 里的 USE_MOCK 改为 false 即可，页面无需改动。</p>
 * <p>数据取自 reverse-crm 48 包实跑结果，数量级与真实一致，便于验证展示与排版。</p>
 */
import type {
  PageResult,
  ReverseArtifact,
  ReverseClassInfo,
  ReverseJob,
  ReverseReceipt,
  ReverseToolCall,
} from "./reverseTypes";

const now = Date.now();
const iso = (msAgo: number) => new Date(now - msAgo).toISOString().slice(0, 19).replace("T", " ");

const JOBS: ReverseJob[] = [
  {
    id: 1,
    jobNo: "RV20261111092001",
    name: "CRM UAT 48 包全量逆向",
    sourceType: "TAR",
    sourcePath: "D:/upload/CRM-project",
    status: "DONE",
    stage: "RENDERING",
    progress: 100,
    packageCount: 48,
    unitCount: 1571,
    classCount: 128276,
    methodCount: 66043,
    edgeCount: 858945,
    createdAt: iso(26 * 3600 * 1000),
    startedAt: iso(26 * 3600 * 1000),
    finishedAt: iso(24 * 3600 * 1000),
    createdBy: 1522022,
  },
  {
    id: 2,
    jobNo: "RV20261111101502",
    name: "ordergate 单包验证",
    sourceType: "TAR",
    sourcePath: "D:/upload/ordergate.tar.gz",
    status: "RUNNING",
    stage: "DECOMPILING",
    progress: 42,
    packageCount: 9,
    unitCount: 812,
    classCount: 64021,
    methodCount: 0,
    edgeCount: 0,
    createdAt: iso(30 * 60 * 1000),
    startedAt: iso(28 * 60 * 1000),
    createdBy: 1522022,
  },
  {
    id: 3,
    jobNo: "RV20261111093003",
    name: "compgate 精简版",
    sourceType: "DIR",
    sourcePath: "D:/upload/compgate",
    status: "FAILED",
    stage: "VALIDATING",
    progress: 85,
    packageCount: 12,
    unitCount: 214,
    classCount: 9241,
    methodCount: 3120,
    edgeCount: 20481,
    errorMsg: "VALIDATING 未通过：filesMissing=3（详见校验回执）",
    createdAt: iso(40 * 3600 * 1000),
    startedAt: iso(40 * 3600 * 1000),
    finishedAt: iso(39 * 3600 * 1000),
    createdBy: 1522022,
  },
  {
    id: 4,
    jobNo: "RV20261111084504",
    name: "pcmgrgate 抽样检查",
    sourceType: "TAR",
    sourcePath: "D:/upload/pcmgrgate.tar.gz",
    status: "CANCELED",
    stage: "INDEXING",
    progress: 61,
    packageCount: 5,
    unitCount: 133,
    classCount: 0,
    methodCount: 0,
    edgeCount: 0,
    createdAt: iso(44 * 3600 * 1000),
    startedAt: iso(44 * 3600 * 1000),
    createdBy: 1522022,
  },
];

const RECEIPTS: Record<number, ReverseReceipt[]> = {
  1: [
    { stage: "EXTRACTING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 96 },
    { stage: "DECOMPILING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 4210 },
    { stage: "INDEXING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 268 },
    { stage: "GRAPHING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 74 },
    {
      stage: "VALIDATING",
      status: "PASS",
      checks: 10,
      errors: 0,
      warnings: 0,
      seconds: 41,
      detailJson: JSON.stringify({
        evidence: { classesWithEvidence: 10258, classesTotal: 10258, methodsWithLine: 66043, methodsTotal: 66043, filesMissing: 0 },
      }),
    },
    { stage: "RENDERING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 132 },
  ],
  2: [
    { stage: "EXTRACTING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 21 },
    { stage: "DECOMPILING", status: "WARN", checks: 1, errors: 0, warnings: 0, seconds: 0 },
  ],
  3: [
    { stage: "EXTRACTING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 12 },
    { stage: "DECOMPILING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 640 },
    { stage: "INDEXING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 38 },
    { stage: "GRAPHING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 9 },
    {
      stage: "VALIDATING",
      status: "FAIL",
      checks: 10,
      errors: 1,
      warnings: 0,
      seconds: 6,
      detailJson: JSON.stringify({
        evidence: { classesWithEvidence: 9238, classesTotal: 9241, filesMissing: 3 },
        failures: ["KG004: 3 个类的源码文件不存在"],
      }),
    },
  ],
  4: [{ stage: "EXTRACTING", status: "PASS", checks: 1, errors: 0, warnings: 0, seconds: 17 }],
};

const ARTIFACTS: Record<number, ReverseArtifact[]> = {
  1: [
    { id: 11, jobId: 1, kind: "HTML_STANDALONE", bytes: 28521267, sha256: "9f3c1a7be4d05c8a12f6b7c9d0e1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3", storage: "OSS", previewable: true },
    { id: 12, jobId: 1, kind: "HTML_ARCHIFY", bytes: 28090368, sha256: "1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f809", storage: "OSS", previewable: true },
    { id: 13, jobId: 1, kind: "JSON_VIEW", bytes: 28000000, sha256: "3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b", storage: "LOCAL" },
    { id: 14, jobId: 1, kind: "RECEIPT", bytes: 618, sha256: "5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d", storage: "LOCAL" },
  ],
  3: [
    { id: 31, jobId: 3, kind: "RECEIPT", bytes: 512, sha256: "7a8b9c0d1e2f3a4b5c6d7e8f901a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3", storage: "LOCAL" },
  ],
};

const CLASSES: ReverseClassInfo[] = [
  { fqn: "com/huawei/crm3ms/order/gate/splitandexe/call/OrderSplitAndExeCall", name: "OrderSplitAndExeCall", pkg: "com.huawei.crm3ms.order.gate.splitandexe.call", module: "ordergate", kind: "class", methodCount: 27, filePath: "src-decompiled/com.huawei.crm3ms.omf_gate-c11/.../OrderSplitAndExeCall.java", startLine: 1, endLine: 700 },
  { fqn: "com/huawei/crm3ms/order/service/common/logic/OrderDictAgent", name: "OrderDictAgent", pkg: "com.huawei.crm3ms.order.service.common.logic", module: "ordergate", kind: "class", methodCount: 9, filePath: "src-decompiled/com.huawei.crm3ms.omf_service-c11/.../OrderDictAgent.java", startLine: 1, endLine: 214 },
  { fqn: "com/huawei/crm3ms/order/service/common/utils/BaseCall", name: "BaseCall", pkg: "com.huawei.crm3ms.order.service.common.utils", module: "ordergate", kind: "class", methodCount: 0, filePath: "src-decompiled/com.huawei.crm3ms.omf_service-c11/.../BaseCall.java", startLine: 1, endLine: 15 },
  { fqn: "com/huawei/crm3ms/order/gate/call/OrderProcessListenerCall", name: "OrderProcessListenerCall", pkg: "com.huawei.crm3ms.order.gate.call", module: "ordergate", kind: "class", methodCount: 12, filePath: "src-decompiled/com.huawei.crm3ms.omf_gate-c11/.../OrderProcessListenerCall.java", startLine: 1, endLine: 320 },
];

const TOOL_CALLS: ReverseToolCall[] = [
  { id: 1, jobId: 1, toolName: "reverse_package_deps", argsJson: '{"jobId":1,"module":"ordergate","topN":5}', resultRows: 5, elapsedMs: 38, createdAt: iso(120000) },
  { id: 2, jobId: 1, toolName: "reverse_class_detail", argsJson: '{"jobId":1,"fqn":"com/huawei/crm3ms/order/gate/splitandexe/call/OrderSplitAndExeCall"}', resultRows: 1, elapsedMs: 21, createdAt: iso(118000) },
];

const LOGS = [
  "[09:20:01] stage EXTRACTING start",
  "[09:20:01] scan archives: 48 files, 19.1 GB",
  "[09:21:37] survey done: entries=48 classes=188253 jars=1571",
  "[09:21:37] stage DECOMPILING start",
  "[09:25:12] [unit  120/1571] com.huawei.crm3ms.omf_gate-c11-0.0.1-SNAPSHOT",
  "[09:31:48] [unit  480/1571] com.huawei.crm3ms.omf_service-c11-0.0.1-SNAPSHOT",
  "[09:38:20] [unit  812/1571] com.huawei.crm3ms.crm_order-c11-0.0.1-SNAPSHOT",
  "[09:44:02] [unit 1204/1571] com.huawei.crm3ms.protocol_gate-c11-0.0.1-SNAPSHOT",
  "[09:48:09] decompile done: java=188253 failed=0 dedup=223",
  "[09:48:09] stage INDEXING start",
  "[09:48:11] parse classes: 128276 (business 10258)",
  "[09:52:37] index-all.json written 208.1 MB",
  "[09:52:39] graph-all.json written 189.4 MB",
  "[09:52:41] graph-view.json written 26.7 MB, import class/edge to db",
  "[09:52:49] db import done: classes=10258 edges=56899",
  "[09:52:49] stage GRAPHING start",
  "[09:53:03] stage VALIDATING start",
  "[09:53:44] validate KG: checks=10 passed=10 errors=0 warnings=0",
  "[09:53:44] evidence: classes 10258/10258, methods 66043/66043, filesMissing=0",
  "[09:53:44] stage RENDERING start",
  "[09:55:56] structure-archify-standalone.html 27.2 MB sha256=9f3c1a7b...",
];

const delay = (ms: number) => new Promise((r) => setTimeout(r, ms));

export const mockReverse = {
  async listJobs(params: { name?: string; status?: string; pageNum?: number; pageSize?: number }): Promise<PageResult<ReverseJob>> {
    await delay(220);
    const kw = (params.name || "").trim();
    const st = params.status || "";
    let list = JOBS.filter(
      (j) => (!kw || j.name.includes(kw) || j.jobNo.includes(kw)) && (!st || j.status === st)
    );
    list = list.slice().sort((a, b) => (b.createdAt || "").localeCompare(a.createdAt || ""));
    const total = list.length;
    const pageNum = params.pageNum || 1;
    const pageSize = params.pageSize || 10;
    return { records: list.slice((pageNum - 1) * pageSize, pageNum * pageSize), total };
  },

  async getJob(id: number): Promise<ReverseJob> {
    await delay(160);
    const job = JOBS.find((j) => j.id === id);
    if (!job) throw new Error("作业不存在");
    return { ...job };
  },

  async createJob(payload: { name: string; sourceType: string; sourcePath: string }): Promise<ReverseJob> {
    await delay(320);
    const job: ReverseJob = {
      id: Math.max(...JOBS.map((j) => j.id)) + 1,
      jobNo: "RV" + new Date().toISOString().replace(/[-:TZ.]/g, "").slice(0, 14),
      name: payload.name,
      sourceType: payload.sourceType as ReverseJob["sourceType"],
      sourcePath: payload.sourcePath,
      status: "QUEUED",
      stage: null,
      progress: 0,
      packageCount: 0,
      unitCount: 0,
      classCount: 0,
      methodCount: 0,
      edgeCount: 0,
      createdAt: iso(0),
      createdBy: 1522022,
    };
    JOBS.unshift(job);
    return { ...job };
  },

  async cancelJob(id: number): Promise<void> {
    await delay(180);
    const job = JOBS.find((j) => j.id === id);
    if (job) job.status = "CANCELED";
  },

  async rerunJob(id: number): Promise<ReverseJob> {
    await delay(200);
    const job = JOBS.find((j) => j.id === id);
    if (!job) throw new Error("作业不存在");
    job.status = "QUEUED";
    job.progress = 0;
    job.stage = null;
    job.errorMsg = null;
    return { ...job };
  },

  async getReceipts(jobId: number): Promise<ReverseReceipt[]> {
    await delay(140);
    return RECEIPTS[jobId] || [];
  },

  async getArtifacts(jobId: number): Promise<ReverseArtifact[]> {
    await delay(140);
    return ARTIFACTS[jobId] || [];
  },

  async getLogs(jobId: number, tail = 20): Promise<string[]> {
    await delay(120);
    return LOGS.slice(-tail);
  },

  async searchClasses(jobId: number, kw: string, limit = 20): Promise<ReverseClassInfo[]> {
    await delay(180);
    const k = (kw || "").trim();
    const list = k ? CLASSES.filter((c) => c.name.includes(k) || c.fqn.includes(k)) : CLASSES;
    return list.slice(0, limit);
  },

  async getToolCalls(jobId: number): Promise<ReverseToolCall[]> {
    await delay(120);
    return TOOL_CALLS.filter((t) => t.jobId === jobId);
  },

  /** 预览地址：mock 下返回 public/demo 里的演示结构图，接后端后改为一次性 token 地址 */
  async getPreviewUrl(artifactId: number): Promise<string> {
    await delay(120);
    return artifactId === 11 || artifactId === 12 ? "./demo/structure-demo.html" : "";
  },

  async chat(jobId: number, question: string): Promise<{ content: string; toolCalls: ReverseToolCall[]; insufficientEvidence: boolean }> {
    await delay(600);
    const q = question || "";
    const toolCalls: ReverseToolCall[] = [
      { id: 99, jobId, toolName: "reverse_package_deps", argsJson: JSON.stringify({ jobId, module: "ordergate", topN: 5 }), resultRows: 5, elapsedMs: 36, createdAt: iso(0) },
    ];
    const content =
      "ordergate 模块被依赖最多的 5 个类（按入边权重汇总）：\n\n" +
      "1. BaseCall — 32 次（com.huawei.crm3ms.order.service.common.utils）\n" +
      "2. OrderDictAgent — 26 次（com.huawei.crm3ms.order.service.common.logic）\n" +
      "3. QueryCustOrderBaseCall — 17 次（com.huawei.crm3ms.order.gate.call）\n" +
      "4. OrderSplitAndExeCall — 15 次（com.huawei.crm3ms.order.gate.splitandexe.call）\n" +
      "5. CustOrderArchiveCall — 13 次（com.huawei.crm3ms.order.gate.call）\n\n" +
      "证据：reverse_package_deps(jobId=" + jobId + ", module=ordergate, topN=5)，返回 5 行。\n" +
      (q.includes("源码") ? "\n源码位置：`src-decompiled/com.huawei.crm3ms.omf_gate-c11/.../OrderSplitAndExeCall.java:1-700`" : "");
    return { content, toolCalls, insufficientEvidence: false };
  },
};
