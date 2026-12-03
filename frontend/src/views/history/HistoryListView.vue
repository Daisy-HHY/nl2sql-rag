<template>
  <div class="page-pad">
    <div class="page-head">
      <div>
        <h2>查询历史与修正轨迹回溯</h2>
        <p>完整留存每次查询的配置指纹、RAG 召回依据、AST 实际使用依据与最多 2 次自动修正记录（PostgreSQL query_record / query_attempt_log）。</p>
      </div>
      <div class="filter-controls">
        <el-input v-model="keyword" placeholder="搜索问题关键词…" clearable style="width: 220px" />
        <el-select v-model="statusFilter" style="width: 160px">
          <el-option label="全部状态" value="ALL" />
          <el-option label="SUCCESS" value="SUCCESS" />
          <el-option label="NEED_CLARIFICATION" value="NEED_CLARIFICATION" />
          <el-option label="REJECTED" value="REJECTED" />
        </el-select>
      </div>
    </div>

    <section class="surface-card panel-pad">
      <el-table :data="filtered" border stripe style="width: 100%">
        <el-table-column prop="queryId" label="ID" width="68">
          <template #default="{ row }">
            <span class="mono">#{{ row.queryId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="查询时间" width="148">
          <template #default="{ row }">
            <span class="mono">{{ row.createdAt }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="databaseName" label="目标库" width="130" show-overflow-tooltip />
        <el-table-column prop="question" label="自然语言问题" min-width="180" show-overflow-tooltip />
        <el-table-column label="最终状态" width="160" align="center">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.finalStatus)" size="small">
              {{ row.finalStatus }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="尝试" width="84" align="center">
          <template #default="{ row }">
            <span class="mono">{{ row.attemptCount }}{{ row.repaired ? ' (已修)' : '' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="耗时 / Tokens" width="126" align="right">
          <template #default="{ row }">
            <span class="mono">{{ row.totalLatencyMs }}ms / {{ row.totalTokens }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="96" align="center" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="openDetail(row.queryId)">轨迹详情</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <el-drawer v-model="drawerVisible" title="查询完整诊断与修正轨迹" size="520px">
      <template v-if="detail">
        <div class="drawer-section">
          <div class="drawer-label">原始问题</div>
          <div class="drawer-q">{{ detail.question }}</div>
        </div>
        <div v-if="detail.finalSql" class="drawer-section">
          <div class="drawer-label">最终执行 SQL</div>
          <pre class="sql-pre mono">{{ detail.finalSql }}</pre>
        </div>
        <EvidenceInspector :query="detail" style="border-left: none; padding: 0" />
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { apiService } from '@/api/service'
import type { QueryExecutionResponse, QueryFinalStatus, QueryHistorySummary } from '@/types/api'
import EvidenceInspector from '@/components/EvidenceInspector.vue'

const records = ref<QueryHistorySummary[]>([])
const keyword = ref('')
const statusFilter = ref<'ALL' | QueryFinalStatus>('ALL')
const drawerVisible = ref(false)
const detail = ref<QueryExecutionResponse | null>(null)

const filtered = computed(() =>
  records.value.filter(r => {
    const matchStatus = statusFilter.value === 'ALL' || r.finalStatus === statusFilter.value
    const matchKey = !keyword.value.trim() || r.question.includes(keyword.value.trim())
    return matchStatus && matchKey
  })
)

function statusTagType(status: QueryFinalStatus): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'NEED_CLARIFICATION') return 'warning'
  if (status === 'REJECTED') return 'danger'
  return 'info'
}

async function openDetail(queryId: number): Promise<void> {
  detail.value = await apiService.getQueryDetail(queryId)
  drawerVisible.value = true
}

onMounted(async () => {
  records.value = await apiService.listHistory()
})
</script>

<style scoped>
.page-pad {
  padding: 20px 24px 36px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 12px;
}

.page-head h2 {
  margin: 0 0 4px;
  font-size: 18px;
}

.page-head p {
  margin: 0;
  color: var(--ink-muted);
  font-size: 13px;
}

.filter-controls {
  display: flex;
  gap: 8px;
}

.panel-pad {
  padding: 14px 16px;
}

.drawer-section {
  margin-bottom: 14px;
}

.drawer-label {
  font-size: 11.5px;
  font-weight: 700;
  color: var(--ink-muted);
  margin-bottom: 4px;
}

.drawer-q {
  font-weight: 600;
  font-size: 14px;
}

.sql-pre {
  margin: 0;
  background: #0F172A;
  color: #E2E8F0;
  padding: 10px 12px;
  border-radius: 6px;
  font-size: 12px;
  overflow-x: auto;
}
</style>
