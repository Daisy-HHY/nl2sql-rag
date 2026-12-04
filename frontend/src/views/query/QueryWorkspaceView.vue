<template>
  <div class="query-page">
    <!-- Center Workspace -->
    <main class="main-col">
      <!-- Fused Style 2 Elevated Semantic Query Composer -->
      <QueryComposer
        v-model="questionInput"
        :database-name="store.activeDatabase?.dbName ?? '校园学生与选课库'"
        :snapshot-version="store.activeDatabase?.activeSnapshot ?? 'schema_campus_20261203_v1'"
        :loading="store.isQueryRunning"
        @submit="handleRunQuery"
      />

      <!-- 6-Stage Controlled Workflow Pipeline Stepper -->
      <div class="stepper">
        <div
          v-for="(step, index) in displaySteps"
          :key="step.name"
          class="step-chip"
          :class="step.state"
        >
          <div class="step-title">{{ index + 1 }}. {{ step.name }}</div>
          <div class="mono step-ms">{{ step.durationMs }}</div>
        </div>
      </div>

      <!-- Semantic Feedback Banner (Idle vs 4 Execution States) -->
      <div v-if="!query" class="status-banner status-IDLE">
        <div class="status-text">
          <strong>待查询</strong>
          <span class="status-sep">—</span>
          <span>请输入自然语言问题，或点击上方快捷演示发起真实检索与校验。</span>
        </div>
        <span class="mono status-tag">尝试 - 次 · -</span>
      </div>

      <div v-else class="status-banner" :class="`status-${query.finalStatus}`">
        <div class="status-text">
          <strong>{{ query.badgeText }}</strong>
          <span class="status-sep">—</span>
          <span>{{ query.statusMessage }}</span>
        </div>
        <span class="mono status-tag">
          尝试 {{ query.attemptCount }} 次 · {{ query.diagnostics.totalLatencyMs }}ms
        </span>
      </div>

      <!-- Idle Welcome Card before first query -->
      <section v-if="!query" class="surface-card idle-card">
        <div class="idle-title">尚未执行查询</div>
        <p class="idle-desc">
          提交问题后，系统将依次执行意图预检、Schema 混合检索与外键图补全、相似示例检索、LLM 结构化生成、JSqlParser 四层静态校验及只读 SQLite 执行，并在此展示真实表格、规则图表与双轨依据。
        </p>
      </section>

      <!-- SUCCESS: Result Tabs (Table / Rule-based ECharts / SQL) -->
      <template v-else-if="query.finalStatus === 'SUCCESS' && query.result">
        <section class="surface-card result-card">
          <div class="result-tabs-head">
            <div class="tab-group">
              <button
                type="button"
                class="tab-btn"
                :class="{ active: activeTab === 'table' }"
                @click="activeTab = 'table'"
              >
                数据表格（{{ query.result.rowCount }} 行）
              </button>
              <button
                v-if="query.chartRecommendation.supported"
                type="button"
                class="tab-btn"
                :class="{ active: activeTab === 'chart' }"
                @click="activeTab = 'chart'"
              >
                规则推荐图表（{{ query.chartRecommendation.chartType === 'bar' ? '柱状图' : '折线图' }}）
              </button>
              <button
                type="button"
                class="tab-btn"
                :class="{ active: activeTab === 'sql' }"
                @click="activeTab = 'sql'"
              >
                最终执行 SQL
              </button>
            </div>
            <span class="mono result-meta">
              LIMIT {{ query.result.previewLimit }} · truncated={{ query.result.truncated }} ·
              {{ query.diagnostics.sqlExecMs }}ms
            </span>
          </div>

          <div v-if="activeTab === 'table'">
            <el-table :data="query.result.rows" border stripe style="width: 100%">
              <el-table-column
                v-for="col in query.result.columns"
                :key="col.name"
                :prop="col.name"
                :label="`${col.label} (${col.name})`"
                :align="col.dataType === 'STRING' ? 'left' : 'right'"
              >
                <template #default="{ row }">
                  <span :class="{ mono: col.dataType !== 'STRING', 'num-cell': col.dataType === 'NUMBER' }">
                    {{ row[col.name] }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <div v-else-if="activeTab === 'chart' && query.chartRecommendation.supported">
            <AutoChart
              :recommendation="query.chartRecommendation"
              :rows="query.result.rows"
              :truncated="query.result.truncated"
              :preview-limit="query.result.previewLimit"
            />
          </div>

          <div v-else>
            <div class="sql-toolbar">
              <span class="sql-badge mono">VALIDATED_SQL · JSqlParser 通过</span>
              <el-button size="small" @click="copySql">复制 SQL</el-button>
            </div>
            <pre class="sql-pre mono">{{ query.finalSql }}</pre>
          </div>
        </section>

        <!-- Persistent Validated SQL Card when viewing Table or Chart -->
        <section v-if="activeTab !== 'sql' && query.finalSql" class="surface-card sql-card">
          <div class="sql-toolbar">
            <span class="sql-card-title">最终只读执行 SQL（已通过 JSqlParser 4 层校验）</span>
            <div class="sql-actions">
              <span class="sql-badge mono">VALIDATED_SQL</span>
              <el-button size="small" @click="copySql">复制</el-button>
            </div>
          </div>
          <pre class="sql-pre mono">{{ query.finalSql }}</pre>
        </section>
      </template>

      <!-- NEED_CLARIFICATION Branch -->
      <section v-else-if="query.finalStatus === 'NEED_CLARIFICATION'" class="surface-card branch-card">
        <h3 class="branch-title warn">需要补充业务口径后再生成 SQL</h3>
        <p class="branch-desc">{{ query.statusMessage }}</p>
        <div class="clarify-list">
          <button
            v-for="suggestion in query.clarifySuggestions ?? []"
            :key="suggestion"
            type="button"
            class="clarify-btn"
            @click="handleRunQuery(suggestion)"
          >
            ↳ 改问：{{ suggestion }}
          </button>
        </div>
      </section>

      <!-- REJECTED Branch -->
      <section v-else-if="query.finalStatus === 'REJECTED'" class="surface-card branch-card">
        <h3 class="branch-title danger">四道 SQL 只读安全防线状态</h3>
        <p class="branch-desc">{{ query.statusMessage }}</p>
        <div class="defense-grid">
          <div
            v-for="item in query.securityDefenses ?? []"
            :key="item.layer"
            class="defense-item"
            :class="{ blocked: item.status === 'BLOCKED' }"
          >
            <div class="defense-head">
              <span>{{ item.layer }}</span>
              <span class="mono defense-status">{{ item.status }}</span>
            </div>
            <div class="defense-detail">{{ item.detail }}</div>
          </div>
        </div>
      </section>
      <!-- FAILED Branch -->
      <section v-else-if="query && query.finalStatus === 'FAILED'" class="surface-card branch-card">
        <h3 class="branch-title danger">未能在允许重试次数内生成合法可执行 SQL</h3>
        <p class="branch-desc">{{ query.statusMessage }}</p>
      </section>
    </main>

    <!-- Right Docked RAG vs AST Dual-Track Evidence Inspector -->
    <EvidenceInspector :query="query" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useAppStore } from '@/stores/appStore'
import type { PipelineStep } from '@/types/api'
import QueryComposer from '@/components/QueryComposer.vue'
import AutoChart from '@/components/AutoChart.vue'
import EvidenceInspector from '@/components/EvidenceInspector.vue'

const IDLE_PIPELINE_STEPS: PipelineStep[] = [
  { name: '意图预检', state: 'idle', durationMs: '-' },
  { name: 'Schema 混合检索 + FK 补全', state: 'idle', durationMs: '-' },
  { name: '无泄漏示例检索', state: 'idle', durationMs: '-' },
  { name: 'LLM 结构化生成', state: 'idle', durationMs: '-' },
  { name: 'JSqlParser 静态校验', state: 'idle', durationMs: '-' },
  { name: 'SQLite 只读执行', state: 'idle', durationMs: '-' }
]

const store = useAppStore()
const query = computed(() => store.currentQuery)
const displaySteps = computed(() => query.value?.pipelineSteps ?? IDLE_PIPELINE_STEPS)
const questionInput = ref(store.currentQuery?.question ?? '')
const activeTab = ref<'table' | 'chart' | 'sql'>('table')

async function handleRunQuery(q: string): Promise<void> {
  questionInput.value = q
  await store.executeQuestion(q)
  activeTab.value = 'table'
}

async function copySql(): Promise<void> {
  if (!query.value?.finalSql) return
  try {
    await navigator.clipboard.writeText(query.value.finalSql)
    ElMessage.success('SQL 已复制到剪贴板')
  } catch {
    ElMessage.info('请手动选中上方 SQL 复制')
  }
}
</script>

<style scoped>
.query-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 360px;
  min-height: calc(100vh - 56px);
}

.main-col {
  padding: 18px 22px 32px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.stepper {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 6px;
}

.step-chip {
  border: 1px solid var(--border);
  border-radius: 7px;
  padding: 7px 9px;
  background: var(--bg-surface);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.step-chip.done {
  border-color: var(--emerald-border);
  background: #F0FDF4;
}

.step-chip.warn {
  border-color: var(--amber-border);
  background: var(--amber-bg);
}

.step-chip.error {
  border-color: var(--rose-border);
  background: var(--rose-bg);
}

.step-chip.idle {
  opacity: 0.56;
}

.step-title {
  font-size: 11px;
  font-weight: 600;
  line-height: 1.3;
  color: var(--ink-primary);
}

.step-ms {
  font-size: 11px;
  color: var(--ink-muted);
}

.status-banner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 8px;
  border: 1px solid var(--border);
  font-size: 13px;
}

.status-IDLE {
  background: var(--bg-surface);
  border-color: var(--border);
  color: var(--ink-secondary);
}

.idle-card {
  padding: 20px 18px;
}

.idle-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 6px;
}

.idle-desc {
  margin: 0;
  font-size: 13px;
  color: var(--ink-muted);
  line-height: 1.65;
}

.status-SUCCESS {
  background: var(--emerald-bg);
  border-color: var(--emerald-border);
  color: #065F46;
}

.status-NEED_CLARIFICATION {
  background: var(--amber-bg);
  border-color: var(--amber-border);
  color: #92400E;
}

.status-REJECTED,
.status-FAILED {
  background: var(--rose-bg);
  border-color: var(--rose-border);
  color: #991B1B;
}

.status-sep {
  margin: 0 6px;
}

.status-tag {
  font-size: 11.5px;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.8);
  white-space: nowrap;
  flex-shrink: 0;
}

.result-card,
.sql-card,
.branch-card {
  padding: 14px 16px;
}

.result-tabs-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  border-bottom: 1px solid var(--border);
  padding-bottom: 9px;
  margin-bottom: 12px;
}

.tab-group {
  display: flex;
  gap: 4px;
}

.tab-btn {
  border: none;
  background: transparent;
  padding: 6px 12px;
  border-radius: 6px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-muted);
  cursor: pointer;
  font-family: inherit;
}

.tab-btn:hover {
  color: var(--ink-primary);
}

.tab-btn.active {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

.result-meta {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.num-cell {
  font-weight: 700;
  color: var(--ink-primary);
}

.sql-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
  gap: 8px;
}

.sql-card-title {
  font-size: 12.5px;
  font-weight: 700;
}

.sql-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sql-badge {
  font-size: 10.5px;
  font-weight: 700;
  background: #D1FAE5;
  color: #065F46;
  padding: 2px 7px;
  border-radius: 4px;
}

.sql-pre {
  margin: 0;
  background: #0F172A;
  color: #E2E8F0;
  padding: 12px 14px;
  border-radius: 7px;
  font-size: 12.5px;
  line-height: 1.65;
  overflow-x: auto;
}

.branch-title {
  margin: 0 0 6px;
  font-size: 15px;
}

.branch-title.warn {
  color: #92400E;
}

.branch-title.danger {
  color: #991B1B;
}

.branch-desc {
  margin: 0 0 12px;
  color: var(--ink-secondary);
}

.clarify-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.clarify-btn {
  text-align: left;
  border: 1px solid var(--border-strong);
  background: var(--bg-canvas);
  color: var(--ink-primary);
  padding: 9px 12px;
  border-radius: 7px;
  font-size: 13px;
  cursor: pointer;
  font-family: inherit;
}

.clarify-btn:hover {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.defense-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.defense-item {
  border: 1px solid var(--border);
  background: var(--bg-canvas);
  border-radius: 7px;
  padding: 10px 12px;
}

.defense-item.blocked {
  border-color: #FCA5A5;
  background: var(--rose-bg);
}

.defense-head {
  display: flex;
  justify-content: space-between;
  font-weight: 700;
  font-size: 12.5px;
}

.defense-status {
  font-size: 11px;
}

.defense-detail {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-top: 4px;
}

@media (max-width: 1200px) {
  .query-page {
    grid-template-columns: 1fr;
  }
  .stepper {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
