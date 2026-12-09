<template>
  <!-- 【新增 2026-11-24】来源目录浏览选择对话框（公共组件，自 ReverseJobListView 抽出复用）
       功能：逐级进入本地磁盘目录（数据源 GET /reverse/source/browse）；
             selectFiles=true（作业页）：可勾选包文件，确认回传 { sourcePath, packages }；
             selectFiles=false（问答页）：仅选目录，隐藏文件勾选与选中包按钮，确认回传 { sourcePath, packages: [] }。
       原代码：对话框内联在 ReverseJobListView.vue（模板+逻辑+样式），问答页无法复用。
       【改造 2026-11-24】白名单限制已去掉（用户拍板本地任意目录，2026-11-24），从盘符列表开始浏览。 -->
  <el-dialog
    :model-value="modelValue"
    :title="selectFiles ? '浏览来源目录' : '选择工作目录'"
    width="680px"
    append-to-body
    :close-on-click-modal="false"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <div class="browse-bar">
      <el-button size="small" :disabled="!browseResult?.parent" @click="goParent">
        <el-icon><Back /></el-icon>
        <span style="margin-left: 4px">上一级</span>
      </el-button>
      <span class="browse-path rv-mono" :title="browseResult?.path">
        {{ browseResult?.path || "本地磁盘（请选择进入）" }}
      </span>
    </div>
    <div class="browse-list" v-loading="browseLoading">
      <div
        v-for="d in browseResult?.dirs || []"
        :key="d.path"
        class="browse-row browse-row--dir"
        @click="enterDir(d)"
      >
        <el-icon><Folder /></el-icon>
        <span class="browse-name">{{ d.name }}</span>
        <span class="browse-hint">进入</span>
      </div>
      <template v-if="selectFiles">
        <el-checkbox-group v-model="checkedFiles">
          <div v-for="f in browseResult?.files || []" :key="f.path" class="browse-row">
            <el-checkbox :value="f.path">
              <el-icon style="vertical-align: -2px"><Document /></el-icon>
              <span class="browse-name">{{ f.name }}</span>
              <span class="browse-hint">{{ fmtSize(f.size) }}</span>
            </el-checkbox>
          </div>
        </el-checkbox-group>
      </template>
      <div
        v-if="!browseLoading && !(browseResult?.dirs?.length || browseResult?.files?.length)"
        class="browse-empty"
      >
        空目录（无子目录与包文件）
      </div>
    </div>
    <template #footer>
      <el-button size="small" @click="emit('update:modelValue', false)">取消</el-button>
      <el-button size="small" :disabled="!browseResult?.path" @click="confirmDir">
        {{ dirButtonText }}
      </el-button>
      <el-button
        v-if="selectFiles"
        size="small"
        type="primary"
        :disabled="!checkedFiles.length"
        @click="confirmFiles"
      >
        仅逆向选中包（{{ checkedFiles.length }}）
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { reverseApi } from "@/api/ReverseApi";
import type { SourceBrowseEntry, SourceBrowseResult, SourceBrowserConfirmPayload } from "@/api/reverseTypes";

/**
 * 【新增 2026-11-24】来源目录浏览选择对话框（公共组件）。
 * 功能：从本地磁盘根（盘符列表）逐级浏览（复用 reverseApi.browseSource），确认时 emit confirm
 * 回传 { sourcePath, packages }；selectFiles=false 时为"仅选目录"模式（问答页用，
 * 不展示包文件勾选）。作业页/问答页共用，消除两份漂移。
 * 原代码：无此组件（对话框内联在 ReverseJobListView.vue，问答页无法复用）。
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */

const props = withDefaults(
  defineProps<{
    /** v-model 控制对话框显示 */
    modelValue: boolean;
    /** 是否允许勾选包文件（false=仅选目录模式）；默认 true（作业页行为） */
    selectFiles?: boolean;
    /** "选择当前目录"按钮文案（作业页传"逆向整个目录"保持原 UI） */
    dirButtonText?: string;
  }>(),
  { selectFiles: true, dirButtonText: "选择当前目录" }
);

const emit = defineEmits<{
  (e: "update:modelValue", v: boolean): void;
  (e: "confirm", payload: SourceBrowserConfirmPayload): void;
}>();

// 浏览状态：当前目录数据 / 加载中 / 勾选的包文件路径
const browseLoading = ref(false);
const browseResult = ref<SourceBrowseResult | null>(null);
const checkedFiles = ref<string[]>([]);

// 每次打开都从本地磁盘根（盘符列表）重新开始并清空勾选（避免上次浏览状态残留）
watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      checkedFiles.value = [];
      loadBrowse("");
    }
  }
);

/** 加载指定目录（path 空=本地盘符列表） */
async function loadBrowse(path: string) {
  browseLoading.value = true;
  try {
    browseResult.value = await reverseApi.browseSource(path || undefined);
  } catch (e: any) {
    ElMessage.error(e?.message || "浏览目录失败");
  } finally {
    browseLoading.value = false;
  }
}

/** 进入子目录（清空勾选，避免跨目录残留） */
async function enterDir(d: SourceBrowseEntry) {
  checkedFiles.value = [];
  await loadBrowse(d.path);
}

/** 返回上一级（盘符根层级 parent 为 null，按钮已禁用） */
async function goParent() {
  if (!browseResult.value?.parent) return;
  checkedFiles.value = [];
  await loadBrowse(browseResult.value.parent);
}

/** 确认选择当前目录：回传 sourcePath 与空 packages（作业页=逆向整个目录；问答页=仅选目录） */
function confirmDir() {
  if (!browseResult.value?.path) return;
  emit("confirm", { sourcePath: browseResult.value.path, packages: [] });
  emit("update:modelValue", false);
}

/** 确认仅逆向选中包：回传 sourcePath 与勾选文件列表（仅 selectFiles 模式） */
function confirmFiles() {
  if (!browseResult.value?.path || !checkedFiles.value.length) return;
  emit("confirm", { sourcePath: browseResult.value.path, packages: [...checkedFiles.value] });
  emit("update:modelValue", false);
}

/** 包文件大小人性化显示（B/KB/MB/GB） */
function fmtSize(n?: number | null) {
  if (n === null || n === undefined) return "";
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`;
  return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`;
}
</script>

<style scoped>
/* 【新增 2026-11-24】自 ReverseJobListView.vue 抽出的浏览对话框样式（原样迁移） */
.browse-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.browse-path {
  flex: 1;
  font-size: 12px;
  color: #475569;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.browse-list {
  min-height: 260px;
  max-height: 380px;
  overflow-y: auto;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  padding: 4px;
}
.browse-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border-radius: 4px;
  font-size: 13px;
}
.browse-row:hover {
  background: #f1f5f9;
}
.browse-row--dir {
  cursor: pointer;
  color: #2563eb;
}
.browse-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.browse-hint {
  font-size: 11.5px;
  color: #9ca3af;
  flex-shrink: 0;
}
.browse-empty {
  padding: 32px 0;
  text-align: center;
  color: #9ca3af;
  font-size: 12.5px;
}
</style>
