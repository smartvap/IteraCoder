<template>
  <div class="ts-container">
    <div class="ts-header">
      <h2 class="ts-title">Token 用量统计</h2>
      <div class="ts-header-actions">
        <el-button size="small" @click="fetchAll">刷新</el-button>
      </div>
    </div>

    <!-- 筛选栏 -->
    <div class="ts-filters">
      <el-radio-group v-model="granularity" size="small" @change="onGranChange">
        <el-radio-button value="hour">今日(时)</el-radio-button>
        <el-radio-button value="day">本月(日)</el-radio-button>
        <el-radio-button value="month">本年(月)</el-radio-button>
        <el-radio-button value="quarter">本年(季)</el-radio-button>
        <el-radio-button value="year">近5年</el-radio-button>
      </el-radio-group>
      <!-- 小时：单选天 -->
      <el-date-picker v-if="granularity==='hour'" v-model="dateSingle" type="date" placeholder="选择日期" size="small" format="YYYY-MM-DD" value-format="YYYY-MM-DD" @change="onDateChange(true)" style="width:165px" />
      <!-- 日：范围选天 -->
      <el-date-picker v-else-if="granularity==='day'" v-model="dateDayRange" type="daterange" range-separator="~" start-placeholder="开始" end-placeholder="结束" size="small" format="YYYY-MM-DD" value-format="YYYY-MM-DD" @change="onDateChange(false)" style="width:260px" />
      <!-- 月：范围选月 -->
      <el-date-picker v-else-if="granularity==='month'" v-model="dateMonthRange" type="monthrange" range-separator="~" start-placeholder="开始月" end-placeholder="结束月" size="small" format="YYYY-MM" value-format="YYYY-MM" @change="onMonthRangeChange" style="width:260px" />
      <!-- 季/年：范围选年 -->
      <template v-else>
        <el-date-picker v-model="dateYearStart" type="year" placeholder="开始年" size="small" format="YYYY" value-format="YYYY" @change="onYearRangeChange" style="width:120px" />
        <span style="color:#9ca3af">~</span>
        <el-date-picker v-model="dateYearEnd" type="year" placeholder="结束年" size="small" format="YYYY" value-format="YYYY" @change="onYearRangeChange" style="width:120px" />
      </template>
    </div>

    <!-- 概览卡片 -->
    <div class="ts-cards">
      <div class="ts-card" v-for="c in cards" :key="c.label" :style="{ borderTopColor: c.color }">
        <div class="ts-card-val" :style="{ color: c.color }">{{ c.value }}</div>
        <div class="ts-card-label">{{ c.label }}</div>
      </div>
    </div>

    <!-- Tab 切换 -->
    <el-tabs v-model="activeTab" class="ts-tabs">
      <el-tab-pane label="用量趋势" name="trend">
        <div class="ts-chart-panel">
          <v-chart :option="trendOption" style="height:420px" autoresize />
        </div>
      </el-tab-pane>
      <el-tab-pane label="模型分布" name="model">
        <div class="ts-model-layout">
          <div class="ts-chart-panel" style="flex:1">
            <v-chart :option="modelPieOption" style="height:360px" autoresize />
          </div>
          <div class="ts-chart-panel" style="flex:1">
            <v-chart :option="typePieOption" style="height:360px" autoresize />
          </div>
        </div>
        <div class="ts-chart-panel" style="margin-top:12px">
          <el-table :data="modelData" size="small">
            <el-table-column prop="label" label="模型" width="130" />
            <el-table-column prop="requests" label="请求" width="80" />
            <el-table-column label="输入" width="90"><template #default="{row}">{{fmtNum(row.promptTokens)}}</template></el-table-column>
            <el-table-column label="输出" width="90"><template #default="{row}">{{fmtNum(row.completionTokens)}}</template></el-table-column>
            <el-table-column label="总量" width="100"><template #default="{row}">{{fmtNum(row.totalTokens)}}</template></el-table-column>
          </el-table>
        </div>
      </el-tab-pane>
      <el-tab-pane label="用量排行" name="rank">
        <div class="ts-ranks">
          <div class="ts-rank-panel">
            <div class="ts-rank-title">用户排行 TOP 20</div>
            <el-table :data="userRank" size="small" max-height="400" stripe>
              <el-table-column type="index" label="#" width="45" />
              <el-table-column prop="label" label="用户" min-width="100" />
              <el-table-column prop="requests" label="请求" width="80" />
              <el-table-column label="输入" width="90">
                <template #default="{ row }">{{ fmtNum(row.promptTokens) }}</template>
              </el-table-column>
              <el-table-column label="输出" width="90">
                <template #default="{ row }">{{ fmtNum(row.completionTokens) }}</template>
              </el-table-column>
              <el-table-column label="总量" width="100" sortable>
                <template #default="{ row }">
                  <span style="font-weight:600;color:#2563eb">{{ fmtNum(row.totalTokens) }}</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <div class="ts-rank-panel">
            <div class="ts-rank-title">IP 排行 TOP 20</div>
            <el-table :data="ipRank" size="small" max-height="400" stripe>
              <el-table-column type="index" label="#" width="45" />
              <el-table-column prop="label" label="IP 地址" min-width="130" />
              <el-table-column prop="requests" label="请求" width="80" />
              <el-table-column label="输入" width="90">
                <template #default="{ row }">{{ fmtNum(row.promptTokens) }}</template>
              </el-table-column>
              <el-table-column label="输出" width="90">
                <template #default="{ row }">{{ fmtNum(row.completionTokens) }}</template>
              </el-table-column>
              <el-table-column label="总量" width="100" sortable>
                <template #default="{ row }">
                  <span style="font-weight:600;color:#2563eb">{{ fmtNum(row.totalTokens) }}</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from "vue"
import VChart from "vue-echarts"
import { use } from "echarts/core"
import { CanvasRenderer } from "echarts/renderers"
import { BarChart, LineChart, PieChart } from "echarts/charts"
import { GridComponent, TooltipComponent, LegendComponent, TitleComponent } from "echarts/components"
import service from "@/http"

use([CanvasRenderer, BarChart, LineChart, PieChart, GridComponent, TooltipComponent, LegendComponent, TitleComponent])

const granularity = ref("day")
const activeTab = ref("trend")
const dateSingle = ref(today())
const dateDayRange = ref<[string,string]>([monthStart(), today()])
const dateMonthRange = ref<[string,string]>([yearStart()+"-01", today().slice(0,7)])
const dateYearStart = ref(String(new Date().getFullYear() - 4))
const dateYearEnd = ref(String(new Date().getFullYear()))

function today() { return new Date().toISOString().slice(0,10) }
function monthStart() { return today().slice(0,8)+"01" }
function yearStart() { return String(new Date().getFullYear()) }
function dayEnd(d: string) { return d + "T23:59:59" }

const startParam = ref("")
const endParam = ref("")

function buildRange() {
  const g = granularity.value
  if (g === "hour") { startParam.value = dateSingle.value + "T00:00:00"; endParam.value = dateSingle.value + "T23:59:59" }
  else if (g === "day") { startParam.value = (dateDayRange.value?.[0]||"") + "T00:00:00"; endParam.value = dayEnd(dateDayRange.value?.[1] || "") }
  else if (g === "month") { startParam.value = (dateMonthRange.value?.[0]||"") + "-01T00:00:00"; const em = dateMonthRange.value?.[1]; endParam.value = em ? em+"-31T23:59:59" : "" }
  else { startParam.value = (dateYearStart.value||"") + "-01-01T00:00:00"; endParam.value = (dateYearEnd.value||"") + "-12-31T23:59:59" }
}

function onGranChange() {
  if (granularity.value === "hour") { dateSingle.value = today() }
  else if (granularity.value === "day") { dateDayRange.value = [monthStart(), today()] }
  else if (granularity.value === "month") { dateMonthRange.value = [yearStart()+"-01", today().slice(0,7)] }
  else { dateYearStart.value = String(new Date().getFullYear() - 4); dateYearEnd.value = String(new Date().getFullYear()) }
  fetchAll()
}
function onDateChange(isHour: boolean) { buildRange(); fetchAll() }
function onMonthRangeChange() { buildRange(); fetchAll() }
function onYearRangeChange() { buildRange(); fetchAll() }

const summary = reactive<any>({})
const userRank = ref<any[]>([])
const ipRank = ref<any[]>([])
const modelData = ref<any[]>([])
const tsData = ref<any[]>([])
const typeData = ref<any[]>([])
const trendOption = ref<any>({})
const modelPieOption = ref<any>({})
const typePieOption = ref<any>({})

const cards = computed(() => [
  { label: "总 Token", value: fmtNum(summary.totalTokens), color: "#2563eb" },
  { label: "输入 Token", value: fmtNum(summary.promptTokens), color: "#10b981" },
  { label: "输出 Token", value: fmtNum(summary.completionTokens), color: "#f59e0b" },
  { label: "缓存命中", value: fmtNum(summary.cacheTokens), color: "#8b5cf6" },
  { label: "总请求数", value: summary.requests || 0, color: "#ec4899" },
  { label: "平均速率", value: (summary.avgTokensPerSecond||0).toFixed(1) + " t/s", color: "#06b6d4" },
  { label: "思考时长", value: fmtMs(summary.avgFirstTokenMs), color: "#f97316" },
])

function fmtMs(ms?: number) { if (!ms) return "0ms"; if (ms >= 1000) return (ms/1000).toFixed(1)+"s"; return Math.round(ms)+"ms" }

function fmtNum(n?: number) { if (!n) return "0"; if (n >= 1e9) return (n/1e9).toFixed(1)+"B"; if (n >= 1e6) return (n/1e6).toFixed(1)+"M"; if (n >= 1e3) return (n/1e3).toFixed(1)+"K"; return String(n) }

function apiUrl(path: string) {
  const p = new URLSearchParams()
  p.set("granularity", granularity.value)
  if (startParam.value) p.set("start", startParam.value)
  if (endParam.value) p.set("end", endParam.value)
  return `/stats-token${path}?${p.toString()}`
}

async function fetchAll() {
  buildRange()
  try {
    const [s, u, ip, m, ts, tp] = await Promise.all([
      service.get(apiUrl("/summary")).then((r:any) => r.data),
      service.get(apiUrl("/by-user")).then((r:any) => r.data),
      service.get(apiUrl("/by-ip")).then((r:any) => r.data),
      service.get(apiUrl("/by-model")).then((r:any) => r.data),
      service.get(apiUrl("/timeseries")).then((r:any) => r.data),
      service.get(apiUrl("/by-type")).then((r:any) => r.data),
    ])
    Object.assign(summary, s || {})
    userRank.value = u || []; ipRank.value = ip || []; modelData.value = m || []; typeData.value = tp || []
    tsData.value = ts || []
    tsData.value = padGaps(tsData.value)
    renderTrend(); renderModelPie(); renderTypePie()
  } catch {}
}

function padGaps(rows: any[]) {
  const map = new Map(rows.map(r => [r.period, r]))
  const periods = periodsForGran()
  return periods.map(p => map.get(p) || { period: p, requests: 0, promptTokens: 0, completionTokens: 0, totalTokens: 0, totalDurationMs: 0 })
}

function periodsForGran() {
  const g = granularity.value
  if (g === "hour") {
    const day = dateSingle.value || today()
    return Array.from({ length: 24 }, (_, h) => `${day} ${String(h).padStart(2, "0")}:00`)
  }
  if (g === "day") {
    const [s, e] = dateDayRange.value || [today(), today()]
    return eachDay(s, e)
  }
  if (g === "month") {
    const [s, e] = dateMonthRange.value || [`${yearStart()}-01`, today().slice(0, 7)]
    return eachMonth(s, e)
  }
  // quarter / year: 年份选择器
  const ys = Number(dateYearStart.value || yearStart())
  const ye = Number(dateYearEnd.value || String(new Date().getFullYear()))
  const out = []
  for (let y = ys; y <= ye; y++) {
    if (g === "quarter") out.push(`${y}-Q1`, `${y}-Q2`, `${y}-Q3`, `${y}-Q4`)
    else out.push(String(y))
  }
  return out
}

function eachDay(s: string, e: string) {
  const out: string[] = []
  const d = new Date(s + "T00:00:00Z")
  const last = new Date(e + "T00:00:00Z")
  while (d <= last) {
    out.push(d.toISOString().slice(0, 10))
    d.setUTCDate(d.getUTCDate() + 1)
  }
  return out
}

function eachMonth(s: string, e: string) {
  const out: string[] = []
  const [sy, sm] = s.split("-").map(Number)
  const [ey, em] = e.split("-").map(Number)
  let y = sy, m = sm
  while (y < ey || (y === ey && m <= em)) {
    out.push(`${y}-${String(m).padStart(2, "0")}`)
    m++; if (m > 12) { m = 1; y++ }
  }
  return out
}

function renderTrend() {
  const data = tsData.value as any[]
  if (!data.length) return
  trendOption.value = {
    tooltip: { trigger: "axis", axisPointer: { type: "cross" } },
    legend: { data: ["总Token(柱)", "输入(柱)", "输出(柱)", "速率(线/t/s)", "思考时长(线/ms)"], top: 0 },
    grid: { left: 70, right: 20, top: 40, bottom: 30 },
    xAxis: { type: "category", data: data.map(d => d.period), axisLabel: { rotate: granularity.value === "hour" ? 45 : 0, fontSize: 11 } },
    yAxis: [
      { type: "value", name: "Token" },
      { type: "value", name: "ms / t/s", axisLabel: { fontSize: 10 } },
    ],
    series: [
      { name: "总Token(柱)", type: "bar", data: data.map(d => d.totalTokens || 0), itemStyle: { color: "#2563eb", borderRadius: [4,4,0,0] }, barWidth: "30%" },
      { name: "输入(柱)", type: "bar", data: data.map(d => d.promptTokens || 0), itemStyle: { color: "#93c5fd", borderRadius: [4,4,0,0] }, barWidth: "30%" },
      { name: "输出(柱)", type: "bar", data: data.map(d => d.completionTokens || 0), itemStyle: { color: "#bfdbfe", borderRadius: [4,4,0,0] }, barWidth: "30%" },
      { name: "速率(线/t/s)", type: "line", yAxisIndex: 1, data: data.map(d => (d.avgTokensPerSecond||0).toFixed(1)), lineStyle: { color: "#f59e0b", width: 2 }, itemStyle: { color: "#f59e0b" }, symbol: "circle", symbolSize: 5, smooth: true },
      { name: "思考时长(线/ms)", type: "line", yAxisIndex: 1, data: data.map(d => Math.round(d.avgFirstTokenMs||0)), lineStyle: { color: "#f97316", width: 2, type: "dashed" }, itemStyle: { color: "#f97316" }, symbol: "diamond", symbolSize: 5, smooth: true },
    ],
  }
}

function renderTypePie() {
  const colors = { chat: "#2563eb", workflow: "#10b981", codegen: "#f59e0b" } as any
  typePieOption.value = {
    tooltip: { trigger: "item", formatter: "{b}: {c} ({d}%)" },
    legend: { orient: "vertical", left: 0, top: 10 },
    series: [{
      type: "pie", radius: ["45%", "75%"], center: ["55%", "50%"],
      data: typeData.value.map((d: any) => ({ name: typeLabel(d.label), value: d.totalTokens || 0, itemStyle: { color: colors[d.label] || "#8b5cf6" } })),
      label: { formatter: "{b}\n{d}%", fontSize: 12 },
    }],
  }
}

function typeLabel(t: string) { const m: any = { chat: "对话", workflow: "工作流", codegen: "代码生成" }; return m[t] || t }

function renderModelPie() {
  const data = modelData.value as any[]
  if (!data.length) return
  modelPieOption.value = {
    tooltip: { trigger: "item", formatter: "{b}: {c} ({d}%)" },
    legend: { orient: "vertical", left: 0, top: 10 },
    series: [{
      type: "pie", radius: ["45%", "75%"], center: ["55%", "50%"],
      data: data.map((d: any) => ({ name: d.modelName || d.model || "未知", value: d.totalTokens || 0 })),
      label: { formatter: "{b}\n{d}%", fontSize: 12 },
    }],
  }
}

onMounted(() => { buildRange(); fetchAll() })
</script>

<style scoped>
.ts-container { padding: 20px 24px; max-width: 1500px; margin: 0 auto; }
.ts-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.ts-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2937; }
.ts-header-actions { display: flex; gap: 8px; }
.ts-filters { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }

.ts-cards { display: flex; gap: 12px; margin-bottom: 16px; }
.ts-card { flex: 1; min-width: 100px; padding: 14px 16px; background: #fff; border-radius: 8px; border: 1px solid #e5e7eb; border-top: 3px solid #e5e7eb; text-align: center; transition: box-shadow .2s; }
.ts-card:hover { box-shadow: 0 2px 8px rgba(0,0,0,.06); }
.ts-card-val { font-size: 22px; font-weight: 700; }
.ts-card-label { font-size: 12px; color: #9ca3af; margin-top: 2px; }

.ts-tabs { margin-top: 4px; }
.ts-chart-panel { background: #fff; border: 1px solid #e5e7eb; border-radius: 8px; padding: 16px; }
.ts-model-layout { display: flex; gap: 16px; }
.ts-ranks { display: flex; gap: 16px; }
.ts-rank-panel { flex: 1; background: #fff; border: 1px solid #e5e7eb; border-radius: 8px; padding: 16px; }
.ts-rank-title { font-size: 14px; font-weight: 600; color: #374151; margin-bottom: 12px; padding-bottom: 8px; border-bottom: 1px solid #e5e7eb; }
</style>
