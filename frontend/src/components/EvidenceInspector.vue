<template>
  <aside class="inspector">
    <div class="insp-head">
      <span class="insp-title">可信依据双轨审计</span>
      <span class="mono insp-sub">RAG vs AST</span>
    </div>

    <div class="kv-grid">
      <div class="kv-item">
        <div class="kv-label">端到端总耗时</div>
        <div class="mono kv-val">
          {{ query ? `${query.diagnostics.totalLatencyMs} ms` : '-' }}
        </div>
      </div>
      <div class="kv-item">
        <div class="kv-label">累计 Token</div>
        <div class="mono kv-val">
          {{ query ? query.diagnostics.promptTokens + query.diagnostics.completionTokens : '-' }}
        </div>
      </div>
    </div>

    <!-- 1. RAG Retrieved Evidence -->
    <section class="insp-box">
      <h4 class="insp-box-title">
        <span>① RAG 检索召回依据</span>
        <span class="mono">RRF + FK BFS</span>
      </h4>
      <div v-if="!query" class="empty-note">尚未执行查询，暂无检索召回依据。</div>
      <template v-else-if="query.retrievedEvidence">
        <div
          v-for="t in query.retrievedEvidence.tables"
          :key="t.tableName"
          class="ev-row"
        >
          <span>
            <strong>{{ t.tableName }}</strong>
            <span class="muted"> {{ t.displayName }}</span>
          </span>
          <span
            class="src-tag mono"
            :class="t.source === 'FK_PATH_COMPLETION' ? 'src-fk' : 'src-rrf'"
          >
            {{ t.source === 'FK_PATH_COMPLETION' ? '外键补全' : `RRF ${t.score}` }}
          </span>
        </div>

        <div class="meta-note">
          <strong>命中业务规则：</strong>
          <span>{{ query.retrievedEvidence.rules.map(r => r.ruleName).join('、') || '无' }}</span>
        </div>

        <div v-if="query.retrievedEvidence.examples.length" class="meta-note">
          <strong>相似示例：</strong>
          <span>{{ query.retrievedEvidence.examples[0].question }}</span>
          <span class="src-tag src-rrf mono" style="margin-left: 4px">
            {{ query.retrievedEvidence.examples[0].score }}
          </span>
        </div>
      </template>
      <div v-else class="empty-note">请求已在预检层熔断，未触发 RAG 检索。</div>
    </section>

    <!-- 2. SQL AST Used Evidence -->
    <section class="insp-box">
      <h4 class="insp-box-title">
        <span>② SQL 实际使用依据</span>
        <span class="mono">JSqlParser AST</span>
      </h4>
      <div v-if="!query" class="empty-note">尚未执行查询，暂无 AST 使用依据。</div>
      <template v-else-if="query.usedEvidence">
        <div class="ev-row">
          <span>实际使用表</span>
          <span class="tag-group">
            <span
              v-for="tbl in query.usedEvidence.tables"
              :key="tbl"
              class="src-tag src-ast mono"
            >
              {{ tbl }}
            </span>
          </span>
        </div>
        <div class="ev-row">
          <span>过滤条件列</span>
          <span class="mono val-text">{{ query.usedEvidence.filterColumns.join(', ') }}</span>
        </div>
        <div class="ev-row">
          <span>连接路径</span>
          <span class="mono val-text">{{ query.usedEvidence.joinPaths.join(' ; ') }}</span>
        </div>
        <div v-if="query.usedEvidence.unusedRetrievedTables.length" class="ev-row">
          <span>召回未使用</span>
          <span class="tag-group">
            <span
              v-for="u in query.usedEvidence.unusedRetrievedTables"
              :key="u"
              class="src-tag src-unused mono"
            >
              {{ u }}
            </span>
          </span>
        </div>
      </template>
      <div v-else class="empty-note">本次未生成可执行 SQL，不产生 AST 使用依据。</div>
    </section>

    <!-- 3. Controlled Repair Trajectory -->
    <section class="insp-box">
      <h4 class="insp-box-title">
        <span>③ 生成与修正轨迹</span>
        <span class="mono">上限 2 次</span>
      </h4>
      <div v-if="!query" class="empty-note">尚未执行查询，暂无生成与修正轨迹。</div>
      <template v-else>
        <div
          v-for="a in query.diagnostics.attempts"
          :key="a.attemptNo"
          class="timeline-item"
          :class="a.validationPassed && a.execPassed ? 'ok' : 'fail'"
        >
          <div class="timeline-head">
            <span>Attempt #{{ a.attemptNo }} · {{ a.errorCategory ?? 'PASSED' }}</span>
            <span class="mono muted">({{ a.latencyMs }}ms)</span>
          </div>
          <div class="timeline-msg">{{ a.diagnosticMsg }}</div>
        </div>
      </template>
    </section>
  </aside>
</template>

<script setup lang="ts">
import type { QueryExecutionResponse } from '@/types/api'

defineProps<{
  query: QueryExecutionResponse | null
}>()
</script>

<style scoped>
.inspector {
  background: var(--bg-surface);
  border-left: 1px solid var(--border);
  padding: 16px 15px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.insp-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  border-bottom: 1px solid var(--border);
  padding-bottom: 10px;
}

.insp-title {
  font-weight: 700;
  font-size: 13.5px;
}

.insp-sub {
  font-size: 11px;
  color: var(--ink-muted);
}

.kv-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.kv-item {
  background: var(--bg-canvas);
  border: 1px solid var(--border);
  border-radius: 7px;
  padding: 8px 10px;
}

.kv-label {
  font-size: 11px;
  color: var(--ink-muted);
}

.kv-val {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-top: 2px;
}

.insp-box {
  border: 1px solid var(--border);
  border-radius: 8px;
  padding: 11px 12px;
  background: var(--bg-canvas);
}

.insp-box-title {
  margin: 0 0 8px;
  font-size: 11.5px;
  letter-spacing: 0.03em;
  color: var(--ink-muted);
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.ev-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
  padding: 5px 0;
  font-size: 12.5px;
  border-bottom: 1px dashed var(--border);
}

.ev-row:last-child {
  border-bottom: none;
}

.ev-row > span:first-child {
  white-space: nowrap;
  flex-shrink: 0;
}

.val-text {
  font-size: 11.5px;
  color: var(--ink-secondary);
  text-align: right;
  word-break: break-word;
}

.tag-group {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 4px;
}

.muted {
  color: var(--ink-muted);
}

.src-tag {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 4px;
  white-space: nowrap;
}

.src-rrf {
  background: #DBEAFE;
  color: #1E40AF;
}

.src-fk {
  background: #FEF3C7;
  color: #92400E;
}

.src-ast {
  background: #D1FAE5;
  color: #065F46;
}

.src-unused {
  background: #E2E8F0;
  color: #64748B;
  text-decoration: line-through;
}

.meta-note {
  margin-top: 8px;
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.5;
}

.empty-note {
  font-size: 12px;
  color: var(--ink-muted);
}

.timeline-item {
  border-left: 2px solid var(--border-strong);
  padding-left: 10px;
  margin-bottom: 10px;
  font-size: 12px;
}

.timeline-item:last-child {
  margin-bottom: 0;
}

.timeline-item.fail {
  border-left-color: var(--amber);
}

.timeline-item.ok {
  border-left-color: var(--emerald);
}

.timeline-head {
  font-weight: 600;
  display: flex;
  justify-content: space-between;
  gap: 6px;
}

.timeline-msg {
  color: var(--ink-secondary);
  margin-top: 2px;
}
</style>
