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
        <el-button type="primary" :loading="rebuilding" @click="handleRebuild('SCHEMA')">
          重建当前库 Schema 索引
        </el-button>
        <el-button :loading="rebuilding" @click="handleRebuild('EXAMPLE')">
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
        </el-radio-group>
      </div>

      <el-table :data="filteredExamples" border stripe>
        <el-table-column prop="datasetSplit" label="数据分区" width="150">
          <template #default="{ row }">
            <el-tag size="small" :type="row.datasetSplit === 'DEMO_CURATED' ? 'success' : 'info'">
              {{ row.datasetSplit }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="sourceDbCode" label="来源库" width="130">
          <template #default="{ row }">
            <span class="mono">{{ row.sourceDbCode }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="question" label="自然语言问句" min-width="240" />
        <el-table-column prop="sqlText" label="核验标准 SQL" min-width="300">
          <template #default="{ row }">
            <code class="mono sql-inline">{{ row.sqlText }}</code>
          </template>
        </el-table-column>
        <el-table-column prop="difficulty" label="难度" width="95" align="center" />
      </el-table>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiService } from '@/api/service'
import type { FewShotExample, IndexSnapshot } from '@/types/api'

const examples = ref<FewShotExample[]>([])
const snapshots = ref<IndexSnapshot[]>([])
const splitFilter = ref<'ALL' | 'DEMO_CURATED' | 'SPIDER_TRAIN'>('ALL')
const rebuilding = ref(false)

const filteredExamples = computed(() =>
  splitFilter.value === 'ALL'
    ? examples.value
    : examples.value.filter(e => e.datasetSplit === splitFilter.value)
)

async function handleRebuild(type: 'SCHEMA' | 'EXAMPLE'): Promise<void> {
  rebuilding.value = true
  setTimeout(() => {
    const tag = `${type.toLowerCase()}_rebuild_${new Date().toISOString().slice(11, 19).replace(/:/g, '')}`
    snapshots.value.unshift({
      id: Date.now(),
      databaseId: type === 'SCHEMA' ? 1 : null,
      databaseName: type === 'SCHEMA' ? '校园学生与选课库' : '全局审核示例库（严禁混入 Dev/Test）',
      indexType: type,
      versionTag: tag,
      embeddingModel: 'bge-m3 / text-embedding-3-small (locked)',
      docCount: type === 'SCHEMA' ? 34 : examples.value.length,
      isActive: true,
      createdAt: '刚刚'
    })
    rebuilding.value = false
    ElMessage.success(`已发布新索引快照：${tag}`)
  }, 350)
}

onMounted(async () => {
  ;[examples.value, snapshots.value] = await Promise.all([
    apiService.listExamples(),
    apiService.listSnapshots()
  ])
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
</style>
