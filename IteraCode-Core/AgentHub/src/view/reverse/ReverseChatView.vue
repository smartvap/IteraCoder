<template>
  <div class="rv-page">
    <!-- 工具条 -->
    <div class="rv-toolbar">
      <div class="rv-toolbar-left">
        <h2 class="rv-title">逆向问答</h2>
        <el-select
          v-model="selectedJobId"
          placeholder="选择已完成作业"
          size="small"
          style="width: 280px"
          @change="handleJobChange"
        >
          <el-option v-for="j in doneJobs" :key="j.id" :label="`${j.name}（${j.jobNo}）`" :value="j.id" />
        </el-select>
        <!-- 【新增 2026-11-24】模型下拉：选项来自 GET /reverse/models，显示名称+可用性，
             本地 Ollama 未拉取的模型（available=false）禁用；默认选中主模型。
             原代码：无模型选择（固定 primary 模型）。 -->
        <el-select
          v-model="selectedModel"
          placeholder="模型"
          size="small"
          style="width: 220px"
          :loading="modelsLoading"
        >
          <el-option
            v-for="m in models"
            :key="m.name"
            :label="modelLabel(m)"
            :value="m.name"
            :disabled="!m.available"
          />
        </el-select>
        <!-- 【移除 2026-11-24】「选择工作目录」按钮已迁移到输入框下方并改名为「工作空间」。
             问题：入口位置太深（藏在顶部工具条），用户要求移到输入框下方并改名。
             原代码：
             <el-button size="small" @click="dirDialogVisible = true">
               <el-icon><FolderOpened /></el-icon>
               <span style="margin-left: 4px">选择工作目录</span>
             </el-button>
             更新时间 2026-11-24 -->
        <span v-if="currentJob" class="rv-muted">
          {{ currentJob.classCount.toLocaleString("zh-CN") }} 类 · {{ currentJob.edgeCount.toLocaleString("zh-CN") }} 依赖边
        </span>
      </div>
      <div class="rv-toolbar-right">
        <el-button size="small" text @click="clearChat">清空会话</el-button>
        <el-button size="small" @click="goDetail" :disabled="!selectedJobId">查看作业</el-button>
      </div>
    </div>

    <!-- 会话 -->
    <div ref="scrollRef" class="rv-chat-scroll">
      <div v-if="messages.length === 0" class="rv-empty">
        <el-icon :size="28"><ChatDotRound /></el-icon>
        <div>向逆向作业提结构性问题</div>
        <div class="rv-muted">回答必须基于工具查询结果，并附带调用记录；没有工具调用时不会被采信</div>
        <div class="quick">
          <el-button v-for="q in quickQuestions" :key="q" size="small" plain @click="ask(q)">{{ q }}</el-button>
        </div>
      </div>

      <div v-for="(m, i) in messages" :key="i">
        <div v-if="m.role === 'user'" class="rv-msg rv-msg--user">
          <div class="rv-bubble-user">{{ m.content }}</div>
        </div>
        <div v-else class="rv-msg">
          <div class="rv-bubble-ai">
            {{ m.content }}
            <!-- 【新增 2026-12-08】流式工具调用进度提示：回答生成中实时显示「正在调用某工具」 -->
            <div v-if="m.activeTool" class="tool-hint">
              <el-icon class="is-loading"><Loading /></el-icon>
              正在调用工具 {{ m.activeTool }}…
            </div>
            <!-- 【新增 2026-11-24】回显本轮实际使用模型（后端 ReverseChatResult.model） -->
            <div v-if="m.model" class="model-tag">模型：{{ m.model }}</div>
            <div v-if="m.insufficientEvidence" class="ev-warn">
              本轮未调用查询工具，结论未采信。请换个更具体的问题，或先确认作业已完成。
            </div>
            <ToolCallPanel v-if="m.toolCalls && m.toolCalls.length" :calls="m.toolCalls" />
          </div>
        </div>
      </div>

      <div v-if="sending && !streamingMsg" class="rv-msg">
        <div class="rv-bubble-ai thinking">正在查询工具并生成回答…</div>
      </div>
    </div>

    <!-- 输入 -->
    <div class="rv-chat-input">
      <div class="input-wrap">
        <el-input
          v-model="draft"
          type="textarea"
          :rows="2"
          resize="none"
          maxlength="500"
          placeholder="例如：ordergate 里被依赖最多的 5 个类"
          @keydown.enter.exact.prevent="send"
        />
        <el-button type="primary" :loading="sending" :disabled="!canSend" @click="send">发送</el-button>
      </div>
      <!-- 【迁移改名 2026-11-24】工作空间行：原为顶部工具条「选择工作目录」按钮（入口太深），
           移到输入框下方并改名「工作空间」；点击仍打开目录浏览对话框（dirDialogVisible），
           右侧显示当前选中作业的来源目录（currentJob.sourcePath），未选时给淡色提示。
           更新时间 2026-11-24 -->
      <div class="workspace-row">
        <el-button size="small" text @click="dirDialogVisible = true">
          <el-icon><FolderOpened /></el-icon>
          <span style="margin-left: 4px">工作空间</span>
        </el-button>
        <span v-if="currentJob?.sourcePath" class="workspace-path" :title="currentJob.sourcePath">
          {{ currentJob.sourcePath }}
        </span>
        <span v-else class="workspace-path workspace-path--empty">未选择 · 点击选择目录匹配逆向作业</span>
      </div>
      <div class="input-hint">Enter 发送 · Shift+Enter 换行 · 回答需附带工具调用记录</div>
    </div>

    <!-- 【新增 2026-11-24】工作目录选择对话框（公共组件，仅选目录模式：
         不展示包文件勾选，确认回传 { sourcePath, packages: [] }） -->
    <SourceBrowserDialog v-model="dirDialogVisible" :select-files="false" @confirm="handleDirConfirm" />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { reverseApi } from "@/api/ReverseApi";
import { getBaseUrl } from "@/http/config";
import type { ReverseChatMessage, ReverseJob, ReverseModelInfo } from "@/api/reverseTypes";
import ToolCallPanel from "@/components/reverse/ToolCallPanel.vue";
import SourceBrowserDialog from "@/components/reverse/SourceBrowserDialog.vue";
import "./reverse-shared.css";

const route = useRoute();
const router = useRouter();

const jobs = ref<ReverseJob[]>([]);
const selectedJobId = ref<number | null>(null);
const messages = ref<ReverseChatMessage[]>([]);
const draft = ref("");
const sending = ref(false);
const scrollRef = ref<HTMLElement | null>(null);
// 【新增 2026-12-08】当前流式渲染中的 assistant 消息（非空时隐藏「正在查询…」占位，
// 避免占位气泡与渐进渲染气泡同时出现）
const streamingMsg = ref<ReverseChatMessage | null>(null);

// 【新增 2026-11-24】模型选择状态：可选模型列表 / 当前选中模型名（空=后端主模型）/ 加载中
const models = ref<ReverseModelInfo[]>([]);
const selectedModel = ref("");
const modelsLoading = ref(false);

// 【新增 2026-11-24】工作目录选择对话框显示状态
const dirDialogVisible = ref(false);

const quickQuestions = [
  "被依赖最多的 5 个类",
  "哪些包跨模块共享",
  "OrderSplitAndExeCall 依赖了谁",
];

const doneJobs = computed(() => jobs.value.filter((j) => j.status === "DONE"));
const currentJob = computed(() => doneJobs.value.find((j) => j.id === selectedJobId.value) || null);
const canSend = computed(() => !!selectedJobId.value && !!draft.value.trim() && !sending.value);

onMounted(async () => {
  loadModels();
  try {
    const res = await reverseApi.listJobs({ pageNum: 1, pageSize: 50 });
    jobs.value = res.records;
    const q = Number(route.query.jobId);
    const pick = doneJobs.value.find((j) => j.id === q) || doneJobs.value[0];
    selectedJobId.value = pick ? pick.id : null;
  } catch (e: any) {
    ElMessage.error(e?.message || "加载作业失败");
  }
});

/**
 * 【新增 2026-11-24】加载可选模型列表（GET /reverse/models）。
 * 功能：默认选中主模型（primary=true）；本地 Ollama 未拉取的模型 available=false
 * 由模板禁用。加载失败不阻断问答（selectedModel 保持空=后端用主模型）。
 * 原代码：无此函数（此前固定 primary 模型）。
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
async function loadModels() {
  modelsLoading.value = true;
  try {
    models.value = await reverseApi.listModels();
    const primary = models.value.find((m) => m.primary && m.available) || models.value.find((m) => m.available);
    selectedModel.value = primary ? primary.name : "";
  } catch (e: any) {
    // 模型列表加载失败不阻断问答：selectedModel 为空时后端回退主模型
    ElMessage.warning(e?.message || "加载模型列表失败，将使用默认主模型");
  } finally {
    modelsLoading.value = false;
  }
}

/** 【新增 2026-11-24】模型选项文案：名称 + 主模型标记 / 本地大小 / 不可用原因 */
function modelLabel(m: ReverseModelInfo) {
  if (!m.available) return `${m.name}（本地未拉取）`;
  const size = m.sizeBytes ? ` · ${fmtSize(m.sizeBytes)}` : "";
  return `${m.name}${m.primary ? "（主模型）" : ""}${size}`;
}

/** 【新增 2026-11-24】模型文件大小人性化显示（B/KB/MB/GB） */
function fmtSize(n?: number | null) {
  if (n === null || n === undefined) return "";
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(0)} MB`;
  return `${(n / 1024 / 1024 / 1024).toFixed(1)} GB`;
}

/**
 * 【新增 2026-11-24】工作目录确认回调：按目录前缀匹配该目录的逆向作业并自动选中。
 * 功能：调 listJobs({ sourcePath })（后端归一化前缀匹配）；DONE 优先取最新（列表按
 * created_at 降序，第一个 DONE 即最新）；匹配到自动选中并清空会话；该目录无作业或
 * 作业均未完成时给出对应提示（问答仅对 DONE 作业有意义，非 DONE 不自动选中）。
 * 原代码：无此函数（此前无目录选择能力）。
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
async function handleDirConfirm(payload: { sourcePath: string; packages: string[] }) {
  try {
    const res = await reverseApi.listJobs({ sourcePath: payload.sourcePath, pageNum: 1, pageSize: 50 });
    const records = res.records || [];
    if (records.length === 0) {
      ElMessage.warning("该目录暂无逆向作业，请先在逆向作业页创建");
      return;
    }
    const pick = records.find((j) => j.status === "DONE");
    if (!pick) {
      ElMessage.warning(`该目录暂无已完成的逆向作业（共 ${records.length} 个作业，均未完成）`);
      return;
    }
    // 合并进作业列表，保证下拉可显示（该作业可能不在初始加载的 50 条里）
    if (!jobs.value.some((j) => j.id === pick.id)) {
      jobs.value = [pick, ...jobs.value];
    }
    selectedJobId.value = pick.id;
    messages.value = [];
    ElMessage.success(`已匹配到该目录作业：${pick.name}（${pick.jobNo}）`);
  } catch (e: any) {
    ElMessage.error(e?.message || "按目录匹配作业失败");
  }
}

function handleJobChange() {
  messages.value = [];
}

function ask(q: string) {
  draft.value = q;
  send();
}

async function send() {
  if (!canSend.value) return;
  const q = draft.value.trim();
  draft.value = "";
  messages.value.push({ role: "user", content: q });
  sending.value = true;
  scrollToBottom();
  // 【新增 2026-12-08】流式问答：改用 SSE 端点 POST /reverse/chat/stream 渐进渲染
  //   （session 开始 → tool 工具进度实时推送 → content 回答分块打字机 → done 完整元数据）。
  // 原代码：
  //   const res = await reverseApi.chat(selectedJobId.value!, q, selectedModel.value || undefined);
  //   messages.value.push({ role: "assistant", content: res.content, toolCalls: res.toolCalls,
  //     insufficientEvidence: res.insufficientEvidence, model: res.model });
  // 问题：同步接口等全部生成完才一次性显示，长回答（含多轮工具调用）等待期间界面无任何反馈。
  // 说明：模型下拉保留（/reverse/models 已含网络模型）；done 事件字段与同步返回体一致，
  //       工具调用面板/未采信提示/模型回显行为不变。
  // @author niezhuangzhuang 更新时间 2026-12-08
  const assistant: ReverseChatMessage = { role: "assistant", content: "" };
  messages.value.push(assistant);
  streamingMsg.value = assistant;
  scrollToBottom();
  try {
    const token = localStorage.getItem("token") || "";
    const res = await fetch(`${getBaseUrl()}/reverse/chat/stream`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
      body: JSON.stringify({
        jobId: selectedJobId.value,
        question: q,
        model: selectedModel.value || undefined,
      }),
    });
    if (!res.ok || !res.body) throw new Error(`HTTP ${res.status}`);
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let eventName = "";
    let dataLines: string[] = [];
    // 单个 SSE 事件分发：tool=工具进度 / content=回答追加 / done=收尾元数据 / error=失败文案
    const dispatch = (name: string, raw: string) => {
      let payload: any;
      try {
        payload = JSON.parse(raw);
      } catch {
        payload = { text: raw };
      }
      if (name === "tool") {
        assistant.activeTool = payload?.toolName || "";
      } else if (name === "content") {
        assistant.content += payload?.text || "";
      } else if (name === "done") {
        assistant.toolCalls = payload?.toolCalls || [];
        assistant.insufficientEvidence = !!payload?.insufficientEvidence;
        assistant.model = payload?.model || undefined;
        assistant.activeTool = undefined;
      } else if (name === "error") {
        assistant.content += (assistant.content ? "\n" : "") + (payload?.message || "问答失败");
        assistant.insufficientEvidence = true;
        assistant.activeTool = undefined;
      }
      scrollToBottom();
    };
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let idx: number;
      while ((idx = buffer.indexOf("\n")) >= 0) {
        const line = buffer.slice(0, idx).replace(/\r$/, "");
        buffer = buffer.slice(idx + 1);
        if (line.startsWith("event:")) {
          eventName = line.slice(6).trim();
        } else if (line.startsWith("data:")) {
          dataLines.push(line.slice(5).trimStart());
        } else if (line === "" && eventName && dataLines.length) {
          dispatch(eventName, dataLines.join("\n"));
          eventName = "";
          dataLines = [];
        }
      }
    }
    // 流结束兜底：清掉进行中的工具提示（done 缺失时保留已渐进渲染的内容）
    assistant.activeTool = undefined;
  } catch (e: any) {
    assistant.content = assistant.content || "查询失败：" + (e?.message || "网络异常，请稍后重试");
    assistant.insufficientEvidence = true;
    assistant.activeTool = undefined;
  } finally {
    streamingMsg.value = null;
    sending.value = false;
    scrollToBottom();
  }
}

function clearChat() {
  messages.value = [];
}

function scrollToBottom() {
  nextTick(() => {
    const el = scrollRef.value;
    if (el) el.scrollTop = el.scrollHeight;
  });
}

function goDetail() {
  if (!selectedJobId.value) return;
  router.push({ name: "reverseJobDetail", params: { id: selectedJobId.value } });
}
</script>

<style scoped>
.quick {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: center;
  margin-top: 6px;
}
.thinking {
  color: #6b7280;
}
/* 【新增 2026-12-08】流式工具调用进度提示（回答生成中实时显示） */
.tool-hint {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #2563eb;
}
.ev-warn {
  margin-top: 8px;
  padding: 7px 10px;
  border-radius: 6px;
  background: #fffbeb;
  border: 1px solid #fde68a;
  color: #b45309;
  font-size: 12px;
  white-space: normal;
}
/* 【新增 2026-11-24】回答所用模型回显标签 */
.model-tag {
  margin-top: 6px;
  font-size: 11px;
  color: #9ca3af;
}
.input-wrap {
  max-width: 900px;
  margin: 0 auto;
  display: flex;
  gap: 8px;
  align-items: flex-end;
}
.input-wrap :deep(.el-textarea__inner) {
  border-radius: 8px;
  font-size: 13px;
}
.input-hint {
  max-width: 900px;
  margin: 6px auto 0;
  font-size: 11.5px;
  color: #9ca3af;
}
/* 【新增 2026-11-24】工作空间行：与 input-hint 风格一致（淡色小字），路径过长省略 */
.workspace-row {
  max-width: 900px;
  margin: 4px auto 0;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: #9ca3af;
}
.workspace-row :deep(.el-button) {
  font-size: 12px;
  color: #6b7280;
  padding: 2px 6px;
}
.workspace-path {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #6b7280;
}
.workspace-path--empty {
  color: #c0c4cc;
}
</style>
