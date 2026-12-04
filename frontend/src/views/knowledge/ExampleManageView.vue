<template>
  <div class="page-pad">
    <div class="page-head">
      <div>
        <h2>示例库与 RAG 索引快照管理</h2>
        <p>
          严格隔离演示审核集与基准训练集（严禁混入 Dev/Test 防泄漏），支持一键重建 Apache Lucene BM25 与本地归一化向量快照。
        </p>
      </div>
      <div class="head-actions">
        <el-button v-if="isAdmin" type="primary" @click="openCreateExample">+ 新增审核示例</el-button>
        <el-button v-if="isAdmin" :loading="rebuilding" @click="handleRebuild('SCHEMA')">
          重建当前库 Schema 索引
        </el-button>
        <el-button v-if="isAdmin" :loading="rebuilding" @click="handleRebuild('EXAMPLE')">
          重建全局示例索引
        </el-button>
      </div>
    </div>

    <!-- Active Snapshots -->
    <section class="surface-card panel-pad">
      <div class="section-title">已发布 RAG 索引版本快照（kb_index_snapshot）</div>
      <el-table :data="snapshots" border>
        <el-table-column prop="versionTag" label="快照版本指纹" width="240">
          <template #default="{ row }">
            <span class="mono" style="font-weight: 600">{{ row.versionTag }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="indexType" label="类型" width="110" align="center">
          <template #default="{ row }">
            <el-tag :type="row.indexType === 'SCHEMA' ? 'primary' : 'warning'" size="small">
              {{ row.indexType }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="databaseName" label="关联数据源" />
        <el-table-column prop="embeddingModel" label="锁定 Embedding 模型" />
        <el-table-column prop="docCount" label="卡片数" width="90" align="right">
          <template #default="{ row }">
            <span class="mono">{{ row.docCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.isActive" type="success" size="small">在线生效</el-tag>
            <el-tag v-else type="info" size="small">历史快照</el-tag>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- Few-Shot Examples -->
    <section class="surface-card panel-pad">
      <div class="filter-bar">
        <div class="section-title" style="margin: 0">已审核相似查询示例库（kb_fewshot_example）</div>
        <el-radio-group v-model="splitFilter" size="small">
          <el-radio-button value="ALL">全部</el-radio-button>
          <el-radio-button value="DEMO_CURATED">DEMO_CURATED</el-radio-button>
          <el-radio-button value="SPIDER_TRAIN">SPIDER_TRAIN</el-radio-button>
          <el-radio-button value="BIRD_TRAIN">BIRD_TRAIN</el-radio-button>
        </el-radio-group>
      </div>

      <el-table :data="filteredExamples" border stripe>
        <el-table-column prop="datasetSplit" label="数据分区" width="145">
          <template #default="{ row }">
            <el-tag size="small" :type="row.datasetSplit === 'DEMO_CURATED' ? 'success' : 'info'">
              {{ row.datasetSplit }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="sourceDbCode" label="来源库" width="125">
          <template #default="{ row }">
            <span class="mono">{{ row.sourceDbCode }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="question" label="自然语言问句" min-width="220" />
        <el-table-column prop="sqlText" label="核验标准 SQL" min-width="280">
          <template #default="{ row }">
            <code class="mono sql-inline">{{ row.sqlText }}</code>
          </template>
        </el-table-column>
        <el-table-column prop="difficulty" label="难度" width="88" align="center" />
        <el-table-column label="审核状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.isApproved ? 'success' : 'warning'" effect="plain">
              {{ row.isApproved ? '已审核' : '待审核' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="isAdmin" label="操作" width="115" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openEditExample(row)">编辑</el-button>
            <el-popconfirm
              title="删除该示例并重建全局示例索引？"
              confirm-button-text="删除"
              cancel-button-text="取消"
              @confirm="handleDeleteExample(row.id)"
            >
              <template #reference>
                <el-button link type="danger" size="small">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- Create / Edit Few-Shot Example Dialog -->
    <el-dialog
      v-model="exampleDialogVisible"
      :title="editingExampleId ? '编辑相似查询示例' : '新增审核查询示例'"
      width="600px"
    >
      <el-form label-position="top">
        <div class="form-row-2">
          <el-form-item label="数据分区（防泄漏隔离，禁止 DEV/TEST）">
            <el-select v-model="exampleForm.datasetSplit" style="width: 100%">
              <el-option value="DEMO_CURATED" label="DEMO_CURATED（中文演示审核集）" />
              <el-option value="SPIDER_TRAIN" label="SPIDER_TRAIN（Spider 训练集）" />
              <el-option value="BIRD_TRAIN" label="BIRD_TRAIN（BIRD 训练集）" />
            </el-select>
          </el-form-item>
          <el-form-item label="来源库编码">
            <el-select v-model="exampleForm.sourceDbCode" filterable allow-create default-first-option style="width: 100%">
              <el-option
                v-for="db in store.databases"
                :key="db.dbCode"
                :value="db.dbCode"
                :label="`${db.dbCode}（${db.dbName}）`"
              />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="自然语言问句">
          <el-input v-model="exampleForm.question" placeholder="如：统计每个学院的必修课门数与平均学分" />
        </el-form-item>
        <el-form-item label="核验标准 SQL（仅限只读 SELECT）">
          <el-input
            v-model="exampleForm.sqlText"
            type="textarea"
            :rows="4"
            placeholder="SELECT c.college_name, COUNT(*) AS course_cnt FROM courses co JOIN colleges c ON co.college_id = c.college_id WHERE co.course_type = 'required' GROUP BY c.college_id, c.college_name"
          />
        </el-form-item>
        <div class="form-row-3">
          <el-form-item label="关联表提示（可选）">
            <el-input v-model="exampleForm.schemaHint" placeholder="如：colleges,courses" />
          </el-form-item>
          <el-form-item label="难度等级">
            <el-select v-model="exampleForm.difficulty" style="width: 100%">
              <el-option value="EASY" label="EASY" />
              <el-option value="MEDIUM" label="MEDIUM" />
              <el-option value="HARD" label="HARD" />
              <el-option value="EXTRA" label="EXTRA" />
            </el-select>
          </el-form-item>
          <el-form-item label="纳入索引检索">
            <el-switch v-model="exampleForm.isApproved" active-text="已审核" inactive-text="停用" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="exampleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingExample" @click="saveExample">保存并重建示例索引</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiService } from '@/api/service'
import { useAppStore } from '@/stores/appStore'
import type { FewShotExample, IndexSnapshot } from '@/types/api'

const store = useAppStore()
const isAdmin = computed(() => store.user.role === 'ADMIN')
const examples = ref<FewShotExample[]>([])
const snapshots = ref<IndexSnapshot[]>([])
const splitFilter = ref<'ALL' | 'DEMO_CURATED' | 'SPIDER_TRAIN' | 'BIRD_TRAIN'>('ALL')
const rebuilding = ref(false)

const exampleDialogVisible = ref(false)
const savingExample = ref(false)
const editingExampleId = ref<number | null>(null)
const exampleForm = ref<{
  datasetSplit: 'DEMO_CURATED' | 'SPIDER_TRAIN' | 'BIRD_TRAIN'
  sourceDbCode: string
  question: string
  sqlText: string
  schemaHint: string
  difficulty: 'EASY' | 'MEDIUM' | 'HARD' | 'EXTRA'
  isApproved: boolean
}>({
  datasetSplit: 'DEMO_CURATED',
  sourceDbCode: 'campus_demo',
  question: '',
  sqlText: '',
  schemaHint: '',
  difficulty: 'MEDIUM',
  isApproved: true
})

const filteredExamples = computed(() =>
  splitFilter.value === 'ALL'
    ? examples.value
    : examples.value.filter(e => e.datasetSplit === splitFilter.value)
)

async function refreshAll(): Promise<void> {
  ;[examples.value, snapshots.value] = await Promise.all([
    apiService.listExamples(),
    apiService.listSnapshots()
  ])
}

async function handleRebuild(type: 'SCHEMA' | 'EXAMPLE'): Promise<void> {
  rebuilding.value = true
  try {
    const snap = await apiService.rebuildIndex(type, type === 'SCHEMA' ? store.activeDatabaseId : null)
    await refreshAll()
    await store.initWorkspace()
    ElMessage.success(`已发布新索引快照：${snap.versionTag}`)
  } finally {
    rebuilding.value = false
  }
}

function openCreateExample(): void {
  editingExampleId.value = null
  exampleForm.value = {
    datasetSplit: 'DEMO_CURATED',
    sourceDbCode: store.activeDatabase?.dbCode ?? 'campus_demo',
    question: '',
    sqlText: '',
    schemaHint: '',
    difficulty: 'MEDIUM',
    isApproved: true
  }
  exampleDialogVisible.value = true
}

function openEditExample(row: FewShotExample): void {
  editingExampleId.value = row.id
  exampleForm.value = {
    datasetSplit: row.datasetSplit,
    sourceDbCode: row.sourceDbCode,
    question: row.question,
    sqlText: row.sqlText,
    schemaHint: row.schemaHint,
    difficulty: row.difficulty,
    isApproved: row.isApproved
  }
  exampleDialogVisible.value = true
}

async function saveExample(): Promise<void> {
  if (!exampleForm.value.question.trim() || !exampleForm.value.sqlText.trim() || !exampleForm.value.sourceDbCode.trim()) {
    ElMessage.warning('请填写来源库编码、自然语言问句与核验标准 SQL')
    return
  }
  savingExample.value = true
  try {
    const payload = {
      datasetSplit: exampleForm.value.datasetSplit,
      sourceDbCode: exampleForm.value.sourceDbCode.trim(),
      question: exampleForm.value.question.trim(),
      sqlText: exampleForm.value.sqlText.trim(),
      schemaHint: exampleForm.value.schemaHint.trim(),
      difficulty: exampleForm.value.difficulty,
      isApproved: exampleForm.value.isApproved
    }
    if (editingExampleId.value) {
      await apiService.updateExample(editingExampleId.value, payload)
      ElMessage.success('示例已更新并自动重建全局示例索引')
    } else {
      await apiService.createExample(payload)
      ElMessage.success('示例已持久化至 PostgreSQL 16 并自动重建全局示例索引')
    }
    exampleDialogVisible.value = false
    await refreshAll()
  } finally {
    savingExample.value = false
  }
}

async function handleDeleteExample(exampleId: number): Promise<void> {
  const res = await apiService.deleteExample(exampleId)
  await refreshAll()
  ElMessage.success(`示例已删除，示例索引已刷新：${res.activeSnapshot ?? '已更新'}`)
}

onMounted(refreshAll)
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

.panel-pad {
  padding: 14px 16px;
}

.section-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-secondary);
  margin-bottom: 12px;
}

.filter-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.sql-inline {
  font-size: 11.5px;
  color: #1E293B;
  word-break: break-word;
  overflow-wrap: break-word;
}

.form-row-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.form-row-3 {
  display: grid;
  grid-template-columns: minmax(0, 1.3fr) minmax(0, 1fr) minmax(0, 1fr);
  gap: 12px;
}
</style>
