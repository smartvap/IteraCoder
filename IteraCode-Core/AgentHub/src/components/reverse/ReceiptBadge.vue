<template>
  <span class="rv-badge" :class="cls" :title="title">
    {{ text }}
  </span>
</template>

<script setup lang="ts">
import { computed } from "vue";
import type { ReverseReceipt } from "@/api/reverseTypes";

const props = defineProps<{
  /** 取 VALIDATING 阶段回执 */
  receipt?: ReverseReceipt | null;
}>();

const title = computed(() => {
  const r = props.receipt;
  if (!r) return "尚未执行结构化校验";
  return `校验 ${r.status} · ${r.checks ?? 0} 项检查 / ${r.errors ?? 0} 错误 / ${r.warnings ?? 0} 警告`;
});

const cls = computed(() => {
  const s = props.receipt?.status;
  if (s === "PASS") return "rv-badge--pass";
  if (s === "WARN") return "rv-badge--warn";
  if (s === "FAIL") return "rv-badge--fail";
  return "rv-badge--none";
});

const text = computed(() => {
  const r = props.receipt;
  if (!r) return "校验：未生成";
  const ev = evidence();
  const base = `校验 ${r.status} · ${r.checks ?? 0} 项 / ${r.errors ?? 0} 错误 / ${r.warnings ?? 0} 警告`;
  return ev ? `${base} · 证据 ${ev}` : base;
});

/** 从 detailJson 中提取证据计数（后端写入，前端只展示，不拼装结论） */
function evidence(): string {
  const raw = props.receipt?.detailJson;
  if (!raw) return "";
  try {
    const d = JSON.parse(raw);
    const e = d.evidence || {};
    if (e.classesTotal) {
      const miss = e.filesMissing ? ` · 缺文件 ${e.filesMissing}` : "";
      return `${e.classesWithEvidence}/${e.classesTotal} 类${miss}`;
    }
  } catch {
    /* detailJson 非法时静默，不阻塞渲染 */
  }
  return "";
}
</script>
