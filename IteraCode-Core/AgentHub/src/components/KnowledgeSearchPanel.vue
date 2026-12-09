<template>
  <div class="ksp">
    <div class="kb-right-head">检索测试</div>
    <div class="kb-right-form">
      <el-input
        v-model="searchQuery"
        size="small"
        placeholder="输入问题或关键词"
        :disabled="!space"
        @keyup.enter="doSearch"
      />
      <div class="kb-right-row">
        <span class="kb-right-label">top_k</span>
        <el-input-number v-model="topK" size="small" :min="1" :max="50" controls-position="right" style="width:110px" />
        <el-select v-model="typeFilter" size="small" clearable placeholder="类型" style="width:110px">
          <el-option label="table" value="table" />
          <el-option label="index" value="index" />
          <el-option label="doc" value="doc" />
        </el-select>
        <el-button size="small" type="primary" :loading="searching" :disabled="!space" @click="doSearch">
          检索
        </el-button>
      </div>
    </div>

    <el-scrollbar class="kb-right-result">
      <div v-for="(h, i) in hits" :key="h.path + i" class="kb-hit">
        <div class="kb-hit-head">
          <el-tag size="small" type="info">{{ h.type || "doc" }}</el-tag>
          <span class="kb-hit-path" :title="h.path" @click="emit('open', h.path)">{{ h.path }}</span>
          <span class="kb-hit-score">{{ h.score?.toFixed(4) }}</span>
        </div>
        <div class="kb-hit-ch">
          <el-tag
            v-for="c in channelList(h.hit_channels)"
            :key="c"
            size="small"
            :type="c === 'vector' ? 'success' : 'warning'"
            effect="plain"
          >{{ c === "vector" ? "向量" : "BM25" }}</el-tag>
        </div>
        <div class="kb-hit-content">{{ h.content }}</div>
      </div>
      <el-empty v-if="searched && hits.length === 0" description="无命中" :image-size="60" />
      <div v-if="!searched" class="kb-right-tip">
        提示：命中来源会标出「向量」与「BM25」两路，二者融合排序（RRF）。
      </div>
    </el-scrollbar>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from "vue"
import { ElMessage } from "element-plus"
import { searchPages, type WikiSearchHit } from "@/api/KnowledgeApi"

const props = defineProps<{ space: string }>()
const emit = defineEmits<{ (e: "open", path: string): void }>()

const searchQuery = ref("")
const topK = ref(5)
const typeFilter = ref("")
const searching = ref(false)
const searched = ref(false)
const hits = ref<WikiSearchHit[]>([])

function channelList(raw?: string): string[] {
  return (raw || "").split("+").map((s) => s.trim()).filter(Boolean)
}

async function doSearch() {
  if (!props.space || !searchQuery.value.trim()) {
    ElMessage.warning("请输入检索词")
    return
  }
  searching.value = true
  try {
    const res: any = await searchPages(props.space, {
      query: searchQuery.value.trim(),
      top_k: topK.value,
      filters: typeFilter.value ? { type: typeFilter.value } : null,
    })
    if (res?.code) {
      hits.value = []
      searched.value = false
      ElMessage.error(res.message || "检索失败")
      return
    }
    hits.value = res?.data || []
    searched.value = true
  } catch (e: any) {
    hits.value = []
    searched.value = false
    ElMessage.error(e?.response?.data?.message || "检索失败")
  } finally {
    searching.value = false
  }
}

watch(() => props.space, () => {
  hits.value = []
  searched.value = false
})
</script>

<style scoped>
.ksp { display: flex; flex-direction: column; flex: 1; min-height: 0; }
.kb-right-head { font-weight: 600; font-size: 13px; margin-bottom: 8px; }
.kb-right-form { display: flex; flex-direction: column; gap: 6px; margin-bottom: 8px; }
.kb-right-row { display: flex; align-items: center; gap: 6px; }
.kb-right-label { color: var(--el-text-color-secondary); font-size: 12px; }
.kb-right-result { flex: 1; min-height: 0; }
.kb-hit { border-bottom: 1px solid var(--el-border-color-lighter); padding: 8px 0; }
.kb-hit-head { display: flex; align-items: center; gap: 6px; }
.kb-hit-path { flex: 1; font-size: 12px; cursor: pointer; color: var(--el-color-primary); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.kb-hit-score { color: var(--el-text-color-secondary); font-size: 12px; }
.kb-hit-ch { display: flex; gap: 4px; margin: 4px 0; }
.kb-hit-content { font-size: 12px; color: var(--el-text-color-regular); white-space: pre-wrap; }
.kb-right-tip { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
