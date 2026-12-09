<template>
  <div>
    <el-table :data="rows" size="small" empty-text="暂无产物" style="width: 100%">
      <el-table-column prop="kindText" label="类型" width="150" />
      <el-table-column label="大小" width="100">
        <template #default="{ row }">{{ formatBytes(row.bytes) }}</template>
      </el-table-column>
      <el-table-column label="sha256" min-width="180">
        <template #default="{ row }">
          <span class="rv-mono" :title="row.sha256">{{ shortSha(row.sha256) }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="storage" label="存储" width="80" />
      <el-table-column label="操作" width="150" align="right">
        <template #default="{ row }">
          <el-button
            v-if="row.previewable"
            text
            size="small"
            type="primary"
            @click="$emit('preview', row)"
          >
            预览
          </el-button>
          <el-button text size="small" @click="$emit('download', row)">下载</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { computed } from "vue";
import type { ArtifactKind, ReverseArtifact } from "@/api/reverseTypes";

const props = defineProps<{ artifacts: ReverseArtifact[] }>();
defineEmits<{ (e: "download", a: ReverseArtifact): void; (e: "preview", a: ReverseArtifact): void }>();

const KIND_TEXT: Record<ArtifactKind, string> = {
  HTML_STANDALONE: "单文件结构图",
  HTML_ARCHIFY: "深色结构图",
  HTML_TREE: "浅色结构图",
  JSON_VIEW: "视图数据 JSON",
  JSON_INDEX: "全量索引 JSON",
  RECEIPT: "校验回执",
  PREVIEW_PNG: "预览截图",
};

const rows = computed(() =>
  props.artifacts.map((a) => ({ ...a, kindText: KIND_TEXT[a.kind] || a.kind }))
);

function formatBytes(n?: number) {
  if (!n) return "-";
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

function shortSha(s?: string) {
  if (!s) return "-";
  return s.slice(0, 12) + "…";
}
</script>
