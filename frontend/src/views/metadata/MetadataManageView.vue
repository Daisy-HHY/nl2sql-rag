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
        <el-button v-if="isAdmin" :loading="syncing" @click="handleSync">JDBC 重新采集元数据</el-button>
        <el-button v-if="isAdmin" type="primary" @click="openRuleDialog">+ 新增业务规则</el-button>
        <el-tag v-else type="info" effect="plain">只读权限（仅 ADMIN 可编辑）</el-tag>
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
              <el-tag v-if="!selectedTable.isVisible" size="small" type="info" style="margin-left: 6px">已隐藏</el-tag>
              <div class="panel-desc">{{ selectedTable.businessDesc || '暂无业务描述' }}</div>
            </div>
            <div class="panel-head-right">
              <el-tag type="success" effect="light">主键：{{ selectedTable.primaryKeyCols || '-' }}</el-tag>
              <el-button v-if="isAdmin" size="small" @click="openTableEdit">编辑表语义</el-button>
            </div>
          </div>

          <el-table :data="selectedTable.columns" border stripe>
            <el-table-column prop="columnName" label="物理列名" width="155">
              <template #default="{ row }">
                <span class="mono" style="font-weight: 600">{{ row.columnName }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="dataType" label="类型" width="95">
              <template #default="{ row }">
                <span class="mono">{{ row.dataType }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="displayName" label="中文业务名" width="130" />
            <el-table-column prop="businessDesc" label="业务含义与枚举说明">
              <template #default="{ row }">
                <div>{{ row.businessDesc || '-' }}</div>
                <div v-if="row.enumDict && Object.keys(row.enumDict).length > 0" class="mono enum-hint">
                  枚举：{{ JSON.stringify(row.enumDict) }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="约束" width="80" align="center">
              <template #default="{ row }">
                <el-tag v-if="row.isPrimaryKey" size="small" type="warning">PK</el-tag>
                <el-tag v-else-if="row.foreignKeyRef" size="small">FK</el-tag>
                <span v-else class="muted">-</span>
              </template>
            </el-table-column>
            <el-table-column label="检索可见" width="88" align="center">
              <template #default="{ row }">
                <el-tag size="small" :type="row.isVisible ? 'success' : 'info'" effect="plain">
                  {{ row.isVisible ? '可见' : '隐藏' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column v-if="isAdmin" label="操作" width="82" align="center" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click="openColumnEdit(row)">编辑</el-button>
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
            <el-table-column v-if="isAdmin" label="操作" width="84" align="center">
              <template #default="{ row }">
                <el-popconfirm
                  title="删除该规则并自动重建 Schema 索引？"
                  confirm-button-text="删除"
                  cancel-button-text="取消"
                  @confirm="handleDeleteRule(row.id)"
                >
                  <template #reference>
                    <el-button link type="danger" size="small">删除</el-button>
                  </template>
                </el-popconfirm>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </div>
    </div>

    <!-- Edit Table Metadata Dialog -->
    <el-dialog v-model="tableDialogVisible" title="编辑表语义说明" width="520px">
      <el-form label-position="top">
        <el-form-item label="物理表名">
          <el-input :model-value="tableForm.tableName" disabled />
        </el-form-item>
        <el-form-item label="中文业务名">
          <el-input v-model="tableForm.displayName" placeholder="如：学生表" />
        </el-form-item>
        <el-form-item label="表业务说明（将写入 Lucene BM25 与向量检索卡片）">
          <el-input v-model="tableForm.businessDesc" type="textarea" :rows="3" placeholder="描述该表的主体实体与常见统计维度" />
        </el-form-item>
        <el-form-item label="是否对 RAG 检索与白名单可见">
          <el-switch v-model="tableForm.isVisible" active-text="可见" inactive-text="隐藏" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tableDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingTable" @click="saveTableEdit">保存并重建索引</el-button>
      </template>
    </el-dialog>

    <!-- Edit Column Metadata Dialog -->
    <el-dialog v-model="colDialogVisible" title="编辑字段语义与枚举字典" width="540px">
      <el-form label-position="top">
        <el-form-item label="物理列名">
          <el-input :model-value="`${selectedTable?.tableName ?? ''}.${colForm.columnName}`" disabled />
        </el-form-item>
        <el-form-item label="中文业务名">
          <el-input v-model="colForm.displayName" placeholder="如：学籍状态" />
        </el-form-item>
        <el-form-item label="字段业务说明">
          <el-input v-model="colForm.businessDesc" type="textarea" :rows="2" placeholder="描述该字段的统计含义、单位或空值约定" />
        </el-form-item>
        <el-form-item label="枚举值映射（每行一条 key=中文说明，留空则清空枚举）">
          <el-input
            v-model="colForm.enumLines"
            type="textarea"
            :rows="4"
            placeholder="enrolled=在读&#10;graduated=已毕业&#10;suspended=休学"
          />
        </el-form-item>
        <el-form-item label="是否对 RAG 检索与白名单可见">
          <el-switch v-model="colForm.isVisible" active-text="可见" inactive-text="隐藏" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="colDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingCol" @click="saveColumnEdit">保存并重建索引</el-button>
      </template>
    </el-dialog>

    <!-- Create Business Rule Dialog -->
    <el-dialog v-model="ruleDialogVisible" title="新增业务口径规则" width="520px">
      <el-form label-position="top">
        <el-form-item label="规则名称">
          <el-input v-model="newRule.ruleName" placeholder="如：优秀学生评定口径" />
        </el-form-item>
        <el-form-item label="触发关键词（逗号分隔）">
          <el-input v-model="newRule.keywords" placeholder="如：优秀学生, 绩点前10%" />
        </el-form-item>
        <el-form-item label="关联表（逗号分隔）">
          <el-input v-model="newRule.relatedTables" placeholder="如：students,enrollments" />
        </el-form-item>
        <el-form-item label="SQL 统计口径说明">
          <el-input v-model="newRule.ruleContent" type="textarea" :rows="3" placeholder="明确过滤与聚合条件" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="ruleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingRule" @click="saveRule">保存规则并重建索引</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useAppStore } from '@/stores/appStore'
import { apiService } from '@/api/service'
import type { BusinessRule, MetaColumn } from '@/types/api'

const store = useAppStore()
const isAdmin = computed(() => store.user.role === 'ADMIN')
const rules = ref<BusinessRule[]>([])
const selectedTableId = ref<number | null>(null)
const syncing = ref(false)

const ruleDialogVisible = ref(false)
const savingRule = ref(false)
const newRule = ref({ ruleName: '', keywords: '', relatedTables: '', ruleContent: '' })

const tableDialogVisible = ref(false)
const savingTable = ref(false)
const tableForm = ref({ id: 0, tableName: '', displayName: '', businessDesc: '', isVisible: true })

const colDialogVisible = ref(false)
const savingCol = ref(false)
const colForm = ref({ id: 0, columnName: '', displayName: '', businessDesc: '', enumLines: '', isVisible: true })

const tables = computed(() => store.activeSchema?.tables ?? [])
const relations = computed(() => store.activeSchema?.relations ?? [])
const selectedTable = computed(
  () => tables.value.find(t => t.id === selectedTableId.value) ?? tables.value[0] ?? null
)

async function loadRules(): Promise<void> {
  rules.value = await apiService.listBusinessRules(store.activeDatabaseId)
  if (!tables.value.some(t => t.id === selectedTableId.value)) {
    selectedTableId.value = tables.value[0]?.id ?? null
  }
}

async function handleSync(): Promise<void> {
  syncing.value = true
  try {
    const res = await apiService.syncDatabase(store.activeDatabaseId)
    await store.initWorkspace()
    ElMessage.success(`JDBC 元数据采集完成（共同步 ${res.syncedTables} 张表），原有中文说明已保留`)
  } finally {
    syncing.value = false
  }
}

function openTableEdit(): void {
  if (!selectedTable.value) return
  tableForm.value = {
    id: selectedTable.value.id,
    tableName: selectedTable.value.tableName,
    displayName: selectedTable.value.displayName,
    businessDesc: selectedTable.value.businessDesc,
    isVisible: selectedTable.value.isVisible
  }
  tableDialogVisible.value = true
}

async function saveTableEdit(): Promise<void> {
  if (!tableForm.value.displayName.trim()) {
    ElMessage.warning('中文业务名不能为空')
    return
  }
  savingTable.value = true
  try {
    const res = await apiService.updateTableMetadata(tableForm.value.id, {
      displayName: tableForm.value.displayName.trim(),
      businessDesc: tableForm.value.businessDesc.trim(),
      isVisible: tableForm.value.isVisible
    })
    await store.initWorkspace()
    selectedTableId.value = tableForm.value.id
    tableDialogVisible.value = false
    ElMessage.success(`表语义已保存至 PostgreSQL 16，已发布索引快照：${res.activeSnapshot ?? '已更新'}`)
  } finally {
    savingTable.value = false
  }
}

function openColumnEdit(col: MetaColumn): void {
  const enumLines = col.enumDict
    ? Object.entries(col.enumDict)
        .map(([k, v]) => `${k}=${v}`)
        .join('\n')
    : ''
  colForm.value = {
    id: col.id,
    columnName: col.columnName,
    displayName: col.displayName,
    businessDesc: col.businessDesc,
    enumLines,
    isVisible: col.isVisible
  }
  colDialogVisible.value = true
}

function parseEnumLines(raw: string): Record<string, string> {
  const trimmed = raw.trim()
  if (!trimmed) return {}
  if (trimmed.startsWith('{')) {
    const parsed = JSON.parse(trimmed) as Record<string, unknown>
    const out: Record<string, string> = {}
    for (const [k, v] of Object.entries(parsed)) {
      if (k.trim()) out[k.trim()] = String(v ?? '').trim()
    }
    return out
  }
  const out: Record<string, string> = {}
  for (const line of trimmed.split(/\r?\n/)) {
    const clean = line.trim()
    if (!clean) continue
    const sepIdx = clean.indexOf('=') >= 0 ? clean.indexOf('=') : clean.indexOf(':')
    if (sepIdx <= 0) {
      throw new Error(`枚举格式无效：「${clean}」，请使用 key=中文说明`)
    }
    const k = clean.slice(0, sepIdx).trim()
    const v = clean.slice(sepIdx + 1).trim()
    if (k) out[k] = v
  }
  return out
}

async function saveColumnEdit(): Promise<void> {
  if (!colForm.value.displayName.trim()) {
    ElMessage.warning('字段中文业务名不能为空')
    return
  }
  let enumDict: Record<string, string>
  try {
    enumDict = parseEnumLines(colForm.value.enumLines)
  } catch (err) {
    ElMessage.warning(err instanceof Error ? err.message : '枚举值格式有误')
    return
  }
  savingCol.value = true
  try {
    const res = await apiService.updateColumnMetadata(colForm.value.id, {
      displayName: colForm.value.displayName.trim(),
      businessDesc: colForm.value.businessDesc.trim(),
      enumDict,
      isVisible: colForm.value.isVisible
    })
    const keepTableId = selectedTable.value?.id ?? null
    await store.initWorkspace()
    selectedTableId.value = keepTableId
    colDialogVisible.value = false
    ElMessage.success(`字段语义已保存，已发布索引快照：${res.activeSnapshot ?? '已更新'}`)
  } finally {
    savingCol.value = false
  }
}

function openRuleDialog(): void {
  newRule.value = {
    ruleName: '',
    keywords: '',
    relatedTables: selectedTable.value?.tableName ?? '',
    ruleContent: ''
  }
  ruleDialogVisible.value = true
}

async function saveRule(): Promise<void> {
  if (!newRule.value.ruleName.trim() || !newRule.value.ruleContent.trim()) {
    ElMessage.warning('请填写规则名称与 SQL 口径说明')
    return
  }
  savingRule.value = true
  try {
    const saved = await apiService.createBusinessRule(store.activeDatabaseId, {
      ruleName: newRule.value.ruleName.trim(),
      keywords: newRule.value.keywords.trim() || '自定义口径',
      ruleContent: newRule.value.ruleContent.trim(),
      relatedTables: newRule.value.relatedTables.trim() || selectedTable.value?.tableName || 'students'
    })
    rules.value.unshift(saved)
    await store.initWorkspace()
    ruleDialogVisible.value = false
    ElMessage.success('业务规则已持久化至 PostgreSQL 16 并重建索引')
  } finally {
    savingRule.value = false
  }
}

async function handleDeleteRule(ruleId: number): Promise<void> {
  const res = await apiService.deleteBusinessRule(ruleId)
  rules.value = rules.value.filter(r => r.id !== ruleId)
  await store.initWorkspace()
  ElMessage.success(`业务规则已删除，索引快照已刷新：${res.activeSnapshot ?? '已更新'}`)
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
  gap: 12px;
  margin-bottom: 12px;
}

.panel-head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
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
