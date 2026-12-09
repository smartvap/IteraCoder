<template>
  <div class="rv-page">
    <!-- 工具条 -->
    <div class="rv-toolbar">
      <div class="rv-toolbar-left">
        <el-button size="small" text @click="goBack">
          <el-icon><ArrowLeft /></el-icon>
        </el-button>
        <h2 class="rv-title">{{ title }}</h2>
        <el-select v-model="currentId" size="small" style="width: 210px" @change="switchArtifact">
          <el-option
            v-for="a in previewables"
            :key="a.id"
            :label="kindText(a.kind)"
            :value="a.id"
          />
        </el-select>
        <span class="rv-muted">{{ bytesText }}</span>
      </div>
      <div class="rv-toolbar-right">
        <el-input
          v-model="manualUrl"
          size="small"
          placeholder="也可粘贴本地 file:/// 结构图路径"
          style="width: 340px"
          clearable
          @keyup.enter="applyManual"
        />
        <el-button size="small" @click="applyManual">打开</el-button>
        <el-button size="small" :disabled="!url" @click="openNewTab">新窗口</el-button>
        <el-button size="small" :disabled="!url" @click="toggleFullscreen">
          {{ fullscreen ? "退出全屏" : "全屏" }}
        </el-button>
        <el-button size="small" type="primary" :disabled="!currentArtifact" @click="download">下载</el-button>
      </div>
    </div>

    <!-- 画布 -->
    <div ref="wrapRef" class="rv-frame-wrap">
      <iframe v-if="url" :src="url" class="rv-frame" sandbox="allow-scripts allow-same-origin allow-downloads" />
      <div v-else class="frame-placeholder">
        <el-icon :size="34"><Picture /></el-icon>
        <div class="ph-title">暂无可预览的结构图</div>
        <div class="ph-desc">
          真实环境：作业完成后，后端生成单文件 HTML 并返回一次性预览地址（5 分钟有效）。<br />
          现在处于 <b>mock 模式</b>，可把已生成的离线结构图路径粘贴到上方输入框直接预览，例如：<br />
          <code>file:///D:/work/CRM/reverse-crm/demo/ordergate-tree.html</code>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { reverseApi } from "@/api/ReverseApi";
import type { ArtifactKind, ReverseArtifact } from "@/api/reverseTypes";
import "./reverse-shared.css";

const route = useRoute();
const router = useRouter();
const jobId = Number(route.params.id);

const wrapRef = ref<HTMLElement | null>(null);
const artifacts = ref<ReverseArtifact[]>([]);
const currentId = ref<number | null>(null);
const url = ref("");
const manualUrl = ref("");
const fullscreen = ref(false);

const KIND_TEXT: Record<ArtifactKind, string> = {
  HTML_STANDALONE: "单文件结构图",
  HTML_ARCHIFY: "深色结构图",
  HTML_TREE: "浅色结构图",
  JSON_VIEW: "视图数据 JSON",
  JSON_INDEX: "全量索引 JSON",
  RECEIPT: "校验回执",
  PREVIEW_PNG: "预览截图",
};

const previewables = computed(() => artifacts.value.filter((a) => a.previewable));
const currentArtifact = computed(() => previewables.value.find((a) => a.id === currentId.value) || null);

const title = computed(() => {
  if (!currentArtifact.value) return "结构图";
  return kindText(currentArtifact.value.kind);
});

const bytesText = computed(() => {
  const b = currentArtifact.value?.bytes;
  if (!b) return "";
  return b > 1024 * 1024 ? `${(b / 1024 / 1024).toFixed(1)} MB` : `${(b / 1024).toFixed(0)} KB`;
});

onMounted(async () => {
  try {
    artifacts.value = await reverseApi.getArtifacts(jobId);
    if (previewables.value.length) {
      currentId.value = previewables.value[0].id;
      await switchArtifact();
    }
  } catch (e: any) {
    ElMessage.error(e?.message || "加载产物失败");
  }
});

async function switchArtifact() {
  if (!currentId.value) return;
  try {
    const u = await reverseApi.getPreviewUrl(currentId.value);
    url.value = u || "";
  } catch (e: any) {
    ElMessage.error(e?.message || "获取预览地址失败");
  }
}

function applyManual() {
  const v = manualUrl.value.trim();
  if (!v) return;
  url.value = v;
}

function openNewTab() {
  if (!url.value) return;
  window.open(url.value, "_blank");
}

async function download() {
  if (!currentArtifact.value) return;
  /**
   * 【修复 2026-11-24】downloadUrl → downloadArtifact（方案 B）
   * 原代码：const a = document.createElement("a");
   *         a.href = reverseApi.downloadUrl(currentArtifact.value.id);
   *         a.target = "_blank"; a.rel = "noreferrer"; a.click();
   * 问题：浏览器 <a> 裸请求下载不带 Authorization header，USE_MOCK=false 时
   *       后端 token 校验 401，下载失败。
   * 方案 B（用户已拍板）：改调 reverseApi.downloadArtifact()，前端 axios 取流
   *       （自动带凭证）+ blob 触发保存，后端零改动。
   * 更新时间：2026-11-24
   */
  await reverseApi.downloadArtifact(currentArtifact.value.id);
}

async function toggleFullscreen() {
  const el = wrapRef.value;
  if (!el) return;
  try {
    if (!document.fullscreenElement) {
      await el.requestFullscreen();
      fullscreen.value = true;
    } else {
      await document.exitFullscreen();
      fullscreen.value = false;
    }
  } catch {
    ElMessage.warning("当前环境不支持全屏");
  }
}

function kindText(k: ArtifactKind) {
  return KIND_TEXT[k] || k;
}

function goBack() {
  router.push({ name: "reverseJobDetail", params: { id: jobId } });
}
</script>

<style scoped>
.frame-placeholder {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #94a3b8;
  background: #f8fafc;
  text-align: center;
  padding: 24px;
}
.ph-title {
  font-size: 14px;
  color: #475569;
  font-weight: 500;
}
.ph-desc {
  max-width: 720px;
  font-size: 12.5px;
  line-height: 1.9;
  color: #6b7280;
}
.ph-desc code {
  background: #eef2f7;
  border-radius: 4px;
  padding: 1px 6px;
  font-family: "JetBrains Mono", Consolas, monospace;
  font-size: 12px;
  color: #1f2937;
  word-break: break-all;
}
</style>
