<template>
  <div class="rv-timeline">
    <div v-for="item in rows" :key="item.key" class="rv-tl-item">
      <span class="rv-tl-dot" :class="dotClass(item)" />
      <div>
        <div class="rv-tl-name">
          {{ item.order }}. {{ item.label }}
          <span v-if="item.active" class="rv-tl-live">进行中</span>
        </div>
        <div class="rv-tl-meta">{{ item.meta }}</div>
      </div>
      <div class="rv-tl-right">
        <span v-if="item.status" class="rv-badge" :class="badgeClass(item.status)">
          {{ item.status }}
        </span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from "vue";
import { REVERSE_STAGES, type ReverseReceipt, type ReverseStage, type ReverseStatus } from "@/api/reverseTypes";

const props = defineProps<{
  receipts: ReverseReceipt[];
  /** 作业当前阶段（RUNNING 时高亮） */
  stage?: ReverseStage | null;
  status?: ReverseStatus;
  /** 失败阶段（用于标红） */
  failedStage?: ReverseStage | null;
}>();

const rows = computed(() => {
  /**
   * 【修复 2026-12-01】执行中回执未落库的阶段按 job.stage 序号推断状态。
   * 原代码：meta 只看回执（有回执=耗时/完成，无回执且非当前阶段=「未开始」）。
   * 问题：后端其余五阶段回执是作业结束时从 pipeline.log 统一解析写入
   * （ReversePipelineRunner.writeReceipts），执行中 EXTRACTING 等阶段即使已跑完
   * 也没有回执，时间线一直显示「未开始」，直到作业 DONE 才一次性变完成。
   * 修复：RUNNING 时若 job.stage 的阶段序号大于本阶段（说明本阶段已执行过），
   * 显示「已完成」（无回执故无耗时/徽标，回执落库后仍以回执为准）。
   * 更新时间 2026-12-01
   */
  const stageIdx = new Map(REVERSE_STAGES.map((s, i) => [s.key, i]));
  const curIdx = props.stage ? (stageIdx.get(props.stage) ?? -1) : -1;
  return REVERSE_STAGES.map((s, i) => {
    const r = props.receipts.find((x) => x.stage === s.key);
    const active = props.status === "RUNNING" && props.stage === s.key;
    const passedNoReceipt = props.status === "RUNNING" && !r && curIdx > i;
    let meta = "未开始";
    if (r) {
      const parts: string[] = [];
      if (r.seconds) parts.push(`耗时 ${formatSec(r.seconds)}`);
      if (r.checks) parts.push(`${r.checks} 项检查`);
      if (r.errors) parts.push(`${r.errors} 错误`);
      if (r.warnings) parts.push(`${r.warnings} 警告`);
      meta = parts.length ? parts.join(" · ") : "完成";
    } else if (active) {
      meta = "执行中…";
    } else if (passedNoReceipt) {
      meta = "已完成";
    }
    return {
      key: s.key,
      label: s.label,
      order: i + 1,
      status: r?.status,
      active,
      failed: props.failedStage === s.key,
      meta,
    };
  });
});

function formatSec(sec: number) {
  if (sec < 60) return `${Math.round(sec)}s`;
  const m = Math.floor(sec / 60);
  const s = Math.round(sec % 60);
  return s ? `${m}m${s}s` : `${m}m`;
}

function dotClass(item: any) {
  if (item.active) return "rv-tl-dot--active";
  if (item.failed) return "rv-tl-dot--fail";
  if (item.status === "PASS") return "rv-tl-dot--pass";
  if (item.status === "WARN") return "rv-tl-dot--warn";
  if (item.status === "FAIL") return "rv-tl-dot--fail";
  return "";
}

function badgeClass(status: string) {
  if (status === "PASS") return "rv-badge--pass";
  if (status === "WARN") return "rv-badge--warn";
  return "rv-badge--fail";
}
</script>

<style scoped>
.rv-tl-right {
  display: flex;
  align-items: center;
}
.rv-tl-live {
  margin-left: 6px;
  font-size: 11px;
  color: #2563eb;
}
</style>
