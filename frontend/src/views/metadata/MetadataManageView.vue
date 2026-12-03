<template>
  <div class="page-pad">
    <div class="page-head">
      <div>
        <h2>元数据与业务口径规则管理</h2>
        <p>
          维护表/字段中文语义说明、枚举值字典、外键图关联及业务口径规则（存储于 PostgreSQL 16，供 Lucene BM25 与向量检索建卡）。
        </p>
      </div>
      <div class="head-actions">
        <el-button @click="handleSync">JDBC 重新采集元数据</el-button>
        <el-button type="primary" @click="ruleDialogVisible = true">+ 新增业务规则</el-button>
      </div>
    </div>

    <div class="meta-grid">
      <!-- Left: Table Selector -->
      <section class="surface-card table-list-card">
        <div class="section-title">数据表目录（{{ tables.length }} 张）</div>
        <button
          v-for="t in tables"
          :key="t.id"
          type="button"
          class="table-item"
          :class="{ active: selectedTable?.id === t.id }"
          @click="selectedTableId = t.id"
        >
          <div>
            <div class="mono tbl-name">{{ t.tableName }}</div>
            <div class="tbl-cn">{{ t.displayName }}</div>
          </div>
          <span class="mono tbl-rows">{{ t.rowCountApprox }} 行</span>
        </button>
      </section>

      <!-- Right: Columns + Foreign Keys + Rules -->
      <div class="meta-detail-col">
        <section v-if="selectedTable" class="surface-card panel-pad">
          <div class="panel-head">
            <div>
              <span class="mono panel-tbl">{{ selectedTable.tableName }}</span>
              <span class="panel-cn">（{{ selectedTable.displayName }}）</span>
              <div class="panel-desc">{{ selectedTable.businessDesc }}</div>
            </div>
            <el-tag type="success" effect="light">主键：{{ selectedTable.primaryKeyCols }}</el-tag>
          </div>

          <el-table :data="selectedTable.columns" border stripe>
            <el-table-column prop="columnName" label="物理列名" width="160">
              <template #default="{ row }">
                <span class="mono" style="font-weight: 600">{{ row.columnName }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="dataType" label="类型" width="100">
              <template #default="{ row }">
                <span class="mono">{{ row.dataType }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="displayName" label="中文业务名" width="130" />
            <el-table-column prop="businessDesc" label="业务含义与枚举说明">
              <template #default="{ row }">
                <div>{{ row.businessDesc }}</div>
                <div v-if="row.enumDict" class="mono enum-hint">
                  枚举：{{ JSON.stringify(row.enumDict) }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="约束" width="90" align="center">
              <template #default="{ row }">
                <el-tag v-if="row.isPrimaryKey" size="small" type="warning">PK</el-tag>
                <el-tag v-else-if="row.foreignKeyRef" size="small">FK</el-tag>
                <span v-else class="muted">-</span>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section class="surface-card panel-pad">
          <div class="section-title">外键与人工关联关系（供 BFS 最短路径补全）</div>
          <el-table :data="relations" border size="small">
            <el-table-column label="源表.列">
              <template #default="{ row }">
                <span class="mono">{{ row.fromTable }}.{{ row.fromColumn }}</span>
              </template>
            </el-table-column>
            <el-table-column label="目标表.列">
              <template #default="{ row }">
                <span class="mono">{{ row.toTable }}.{{ row.toColumn }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="cardinality" label="基数" width="80" align="center" />
            <el-table-column prop="sourceType" label="来源" width="130" align="center">
              <template #default="{ row }">
                <el-tag size="small" :type="row.sourceType === 'FOREIGN_KEY' ? 'success' : 'info'">
                  {{ row.sourceType }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="description" label="业务关系说明" />
          </el-table>
        </section>

        <section class="surface-card panel-pad">
          <div class="section-title">业务口径规则（kb_business_rule · 共 {{ rules.length }} 条）</div>
          <el-table :data="rules" border>
            <el-table-column prop="ruleName" label="规则名称" width="180" />
            <el-table-column prop="keywords" label="触发关键词" width="170" />
            <el-table-column prop="relatedTables" label="关联表" width="110">
              <template #default="{ row }">
                <span class="mono">{{ row.relatedTables }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="ruleContent" label="SQL 口径约束">
              <template #default="{ row }">
                <span class="mono" style="font-size: 12px">{{ row.ruleContent }}</span>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </div>
    </div>

    <el-dialog v-model="ruleDialogVisible" title="新增业务口径规则（Mock 预览）" width="520px">
      <el-form label-position="top">
        <el-form-item label="规则名称">
          <el-input v-model="newRule.ruleName" placeholder="如：优秀学生评定口径" />
        </el-form-item>
        <el-form-item label="触发关键词（逗号分隔）">
          <el-input v-model="newRule.keywords" placeholder="如：优秀学生, 绩点前10%" />
        </el-form-item>
        <el-form-item label="SQL 统计口径说明">
          <el-input v-model="newRule.ruleContent" type="textarea" :rows="3" placeholder="明确过滤与聚合条件" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="ruleDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="saveRule">保存规则</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useAppStore } from '@/stores/appStore'
import { apiService } from '@/api/service'
import type { BusinessRule } from '@/types/api'

const store = useAppStore()
const rules = ref<BusinessRule[]>([])
const selectedTableId = ref<number | null>(null)
const ruleDialogVisible = ref(false)
const newRule = ref({ ruleName: '', keywords: '', ruleContent: '' })

const tables = computed(() => store.activeSchema?.tables ?? [])
const relations = computed(() => store.activeSchema?.relations ?? [])
const selectedTable = computed(
  () => tables.value.find(t => t.id === selectedTableId.value) ?? tables.value[0] ?? null
)

async function loadRules(): Promise<void> {
  rules.value = await apiService.listBusinessRules(store.activeDatabaseId)
  selectedTableId.value = tables.value[0]?.id ?? null
}

async function handleSync(): Promise<void> {
  const res = await apiService.syncDatabase(store.activeDatabaseId)
  await store.initWorkspace()
  ElMessage.success(`JDBC 元数据采集完成（共同步 ${res.syncedTables} 张表），原有中文说明已保留`)
}

async function saveRule(): Promise<void> {
  if (!newRule.value.ruleName.trim() || !newRule.value.ruleContent.trim()) {
    ElMessage.warning('请填写规则名称与 SQL 口径说明')
    return
  }
  const saved = await apiService.createBusinessRule(store.activeDatabaseId, {
    ruleName: newRule.value.ruleName.trim(),
    keywords: newRule.value.keywords.trim() || '自定义口径',
    ruleContent: newRule.value.ruleContent.trim(),
    relatedTables: selectedTable.value?.tableName ?? 'students'
  })
  rules.value.unshift(saved)
  newRule.value = { ruleName: '', keywords: '', ruleContent: '' }
  ruleDialogVisible.value = false
  ElMessage.success('业务规则已持久化至 PostgreSQL 16')
}

watch(() => store.activeDatabaseId, loadRules)
onMounted(loadRules)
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

.head-actions {
  display: flex;
  gap: 8px;
}

.meta-grid {
  display: grid;
  grid-template-columns: 230px minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}

.table-list-card {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.section-title {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--ink-secondary);
  margin-bottom: 10px;
}

.table-item {
  border: 1px solid var(--border);
  background: var(--bg-canvas);
  border-radius: 7px;
  padding: 8px 10px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  text-align: left;
  cursor: pointer;
  font-family: inherit;
}

.table-item.active {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.tbl-name {
  font-weight: 700;
  font-size: 13px;
}

.tbl-cn {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.tbl-rows {
  font-size: 11px;
  color: var(--ink-muted);
}

.meta-detail-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.panel-pad {
  padding: 14px 16px;
}

.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 12px;
}

.panel-tbl {
  font-size: 15px;
  font-weight: 700;
}

.panel-cn {
  color: var(--ink-secondary);
  font-weight: 600;
}

.panel-desc {
  font-size: 12.5px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.enum-hint {
  font-size: 11px;
  color: var(--accent);
  margin-top: 3px;
}

.muted {
  color: var(--ink-muted);
}

@media (max-width: 960px) {
  .meta-grid {
    grid-template-columns: 1fr;
  }
}
</style>
