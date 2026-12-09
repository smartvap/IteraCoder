<template>
  <!-- 【新增 2026-12-01】反编译源码查看弹窗（类检索结果「源码」操作打开）
       功能：调 GET /reverse/jobs/{jobId}/source 拉取行内容（前端自行加行号），
             自动滚动到 startLine 并高亮 startLine–endLine（类索引证据区间）；
             truncated 时顶部警示；标题显示类名、副标题显示文件相对路径。
       原代码：无此组件（此前类检索仅展示行号区间，无法查看源码内容）。 -->
  <el-dialog
    :model-value="modelValue"
    :title="file?.name || '源码查看'"
    width="960px"
    top="5vh"
    append-to-body
    :close-on-click-modal="false"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <div class="sv-bar">
      <span class="sv-path rv-mono" :title="view?.path || file?.filePath">
        {{ view?.path || file?.filePath || "-" }}
      </span>
      <span class="sv-hint" v-if="view">共 {{ view.totalLines }} 行，当前 {{ view.startLine }}–{{ view.endLine }}</span>
    </div>
    <el-alert
      v-if="view?.truncated"
      type="warning"
      :closable="false"
      title="文件过大，内容已截断（仅展示部分行，可按行号区间分段查看）"
      style="margin-bottom: 8px"
    />
    <div class="sv-body" ref="bodyRef" v-loading="loading">
      <template v-if="view">
        <div
          v-for="(text, i) in view.lines"
          :key="i"
          class="sv-line rv-mono"
          :class="{ 'sv-line--hl': inRange(view.startLine + i) }"
        >
          <span class="sv-no">{{ view.startLine + i }}</span>
          <span class="sv-code">{{ text || " " }}</span>
        </div>
      </template>
      <div v-if="!loading && !view?.lines?.length" class="sv-empty">无内容</div>
    </div>
    <template #footer>
      <el-button size="small" @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch, nextTick } from "vue";
import { ElMessage } from "element-plus";
import { reverseApi } from "@/api/ReverseApi";
import type { ReverseClassInfo, SourceViewResult } from "@/api/reverseTypes";

/**
 * 【新增 2026-12-01】反编译源码查看弹窗（公共组件）。
 * 功能：按类检索行（filePath/startLine/endLine）拉取反编译源码行内容，
 *       渲染行号+内容，自动滚动到 startLine 并高亮证据区间；样式风格对齐
 *       SourceBrowserDialog.vue（el-dialog append-to-body + 同款配色）。
 * 原代码：无此组件。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */

const props = defineProps<{
  /** v-model 控制对话框显示 */
  modelValue: boolean;
  /** 作业 ID */
  jobId: number;
  /** 类检索行（filePath/startLine/endLine/name） */
  file: ReverseClassInfo | null;
}>();

const emit = defineEmits<{
  (e: "update:modelValue", v: boolean): void;
}>();

const loading = ref(false);
const view = ref<SourceViewResult | null>(null);
const bodyRef = ref<HTMLElement | null>(null);

// 每次打开重新拉取；关闭时清空避免残留上一次内容
watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      load();
    } else {
      view.value = null;
    }
  }
);

async function load() {
  if (!props.file?.filePath) {
    // 旧作业类索引可能无 filePath（后端约定新作业才有值）
    ElMessage.warning("该类无源码文件路径（旧作业数据缺失），无法查看");
    emit("update:modelValue", false);
    return;
  }
  loading.value = true;
  view.value = null;
  try {
    view.value = await reverseApi.viewSource(
      props.jobId,
      props.file.filePath,
      props.file.startLine || undefined,
      props.file.endLine || undefined
    );
    // 等行渲染完成后定位：滚动到首个高亮行（startLine 处，居中展示）
    await nextTick();
    const el = bodyRef.value?.querySelector(".sv-line--hl") as HTMLElement | null;
    if (el) el.scrollIntoView({ block: "center" });
  } catch (e: any) {
    ElMessage.error(e?.message || "读取源码失败");
    emit("update:modelValue", false);
  } finally {
    loading.value = false;
  }
}

/** 行号是否在本次证据区间（startLine–endLine，即返回内容整体高亮范围） */
function inRange(no: number) {
  const v = view.value;
  return !!v && no >= v.startLine && no <= v.endLine;
}
</script>

<style scoped>
.sv-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}
.sv-path {
  flex: 1;
  font-size: 12px;
  color: #475569;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sv-hint {
  font-size: 11.5px;
  color: #9ca3af;
  flex-shrink: 0;
}
.sv-body {
  height: 60vh;
  overflow: auto;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 4px 0;
  background: #f8fafc;
}
.sv-line {
  display: flex;
  font-size: 12px;
  line-height: 20px;
}
.sv-line--hl {
  background: #fef9c3;
}
.sv-no {
  width: 64px;
  flex-shrink: 0;
  text-align: right;
  padding-right: 10px;
  color: #94a3b8;
  user-select: none;
}
.sv-code {
  white-space: pre;
  flex: 1;
  padding-right: 10px;
  color: #1e293b;
}
.sv-empty {
  padding: 32px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 12.5px;
}
</style>
