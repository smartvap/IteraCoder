<template>
  <div class="tcp">
    <div class="tcp-head" @click="open = !open">
      <span class="tcp-caret">{{ open ? "▾" : "▸" }}</span>
      <span class="tcp-title">工具调用</span>
      <span class="rv-muted">{{ calls.length }} 次</span>
      <span v-if="totalRows === 0" class="tcp-warn">无返回数据</span>
    </div>
    <div v-show="open" class="tcp-body">
      <div v-for="(c, i) in calls" :key="i" class="tcp-row">
        <span class="rv-mono tcp-name">{{ c.toolName }}</span>
        <span class="tcp-args rv-mono" :title="c.argsJson">{{ c.argsJson }}</span>
        <span class="rv-muted">{{ c.resultRows ?? 0 }} 行 · {{ c.elapsedMs ?? 0 }}ms</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from "vue";
import type { ReverseToolCall } from "@/api/reverseTypes";

const props = defineProps<{ calls: ReverseToolCall[] }>();
const open = ref(true);
const totalRows = computed(() => props.calls.reduce((n, c) => n + (c.resultRows || 0), 0));
</script>

<style scoped>
.tcp {
  margin-top: 8px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  background: #f8fafc;
  overflow: hidden;
}
.tcp-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  cursor: pointer;
  font-size: 12px;
  color: #4b5563;
  user-select: none;
}
.tcp-caret {
  color: #9ca3af;
  font-size: 10px;
}
.tcp-title {
  font-weight: 500;
}
.tcp-warn {
  margin-left: auto;
  color: #b45309;
  font-size: 11.5px;
}
.tcp-body {
  border-top: 1px solid #e5e7eb;
  background: #fff;
}
.tcp-row {
  display: grid;
  grid-template-columns: 168px 1fr auto;
  gap: 10px;
  align-items: center;
  padding: 6px 10px;
  font-size: 11.5px;
}
.tcp-row + .tcp-row {
  border-top: 1px dashed #f1f5f9;
}
.tcp-name {
  color: #2563eb;
}
.tcp-args {
  color: #6b7280;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
