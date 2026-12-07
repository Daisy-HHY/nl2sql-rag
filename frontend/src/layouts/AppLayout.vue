<template>
  <div class="layout-root">
    <!-- Top Primary Bar: Brand | Centered Primary Navigation | Context & Account -->
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark mono">SQL</div>
        <span class="brand-name">NL2SQL RAG 工作台</span>
        <span class="mode-badge" :class="isMock ? 'mock' : 'live'">
          <span class="mode-dot" />
          {{ isMock ? 'Mock 预览' : '实时连接' }}
        </span>
      </div>

      <nav class="top-nav" aria-label="主功能导航">
        <div class="top-nav-track">
          <RouterLink
            v-for="item in navItems"
            :key="item.to"
            :to="item.to"
            class="top-nav-item"
            active-class="active"
          >
            <!-- Query Workbench Icon -->
            <svg
              v-if="item.icon === 'query'"
              class="nav-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <polyline points="4 17 10 11 4 5" />
              <line x1="12" y1="19" x2="20" y2="19" />
            </svg>
            <!-- Metadata & Rules Icon -->
            <svg
              v-else-if="item.icon === 'metadata'"
              class="nav-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <ellipse cx="12" cy="5" rx="9" ry="3" />
              <path d="M21 12c0 1.66-4 3-9 3s-9-1.34-9-3" />
              <path d="M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5" />
            </svg>
            <!-- Knowledge & Snapshots Icon -->
            <svg
              v-else-if="item.icon === 'knowledge'"
              class="nav-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <polygon points="12 2 2 7 12 12 22 7 12 2" />
              <polyline points="2 17 12 22 22 17" />
              <polyline points="2 12 12 17 22 12" />
            </svg>
            <!-- History & Audit Icon -->
            <svg
              v-else
              class="nav-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
            >
              <circle cx="12" cy="12" r="10" />
              <polyline points="12 6 12 12 16 14" />
            </svg>
            <span>{{ item.label }}</span>
          </RouterLink>
        </div>
      </nav>

      <div class="topbar-right">
        <el-popover placement="bottom-end" :width="320" trigger="click">
          <template #reference>
            <button
              type="button"
              class="ablation-pill mono"
              :class="{ custom: ablationCode !== 'A7' }"
              title="点击自定义 S / E / R 消融实验开关"
            >
              <span>{{ ablationCode }}</span>
              <span class="pill-sep">·</span>
              <span>S={{ store.ablationFlags.enableSchemaRetrieval ? 'ON' : 'OFF' }}</span>
              <span class="pill-sep">·</span>
              <span>E={{ store.ablationFlags.enableExampleRetrieval ? 'ON' : 'OFF' }}</span>
              <span class="pill-sep">·</span>
              <span>{{ store.ablationFlags.enableRepair ? 'R≤2' : 'R=0' }}</span>
              <span class="pill-caret">▾</span>
            </button>
          </template>

          <div class="ablation-pop">
            <div class="ablation-pop-head">
              <div>
                <div class="ablation-pop-title">查询引擎实验开关</div>
                <div class="ablation-pop-sub">实时作用于后续自然语言查询</div>
              </div>
              <span class="ablation-code-badge mono">{{ ablationCode }}</span>
            </div>

            <div class="ablation-switch-list">
              <div class="ablation-switch-row">
                <div>
                  <div class="ablation-sw-label">S · Schema 混合检索 + FK 补全</div>
                  <div class="ablation-sw-desc">关闭后直接注入目标库全量 Schema</div>
                </div>
                <el-switch v-model="store.ablationFlags.enableSchemaRetrieval" size="small" />
              </div>

              <div class="ablation-switch-row">
                <div>
                  <div class="ablation-sw-label">E · 无泄漏 Few-shot 示例检索</div>
                  <div class="ablation-sw-desc">关闭后执行零示例（Zero-shot）生成</div>
                </div>
                <el-switch v-model="store.ablationFlags.enableExampleRetrieval" size="small" />
              </div>

              <div class="ablation-switch-row">
                <div>
                  <div class="ablation-sw-label">R · JSqlParser 诊断与自动修正</div>
                  <div class="ablation-sw-desc">开启时最多自动修正 2 次（R≤2）</div>
                </div>
                <el-switch v-model="store.ablationFlags.enableRepair" size="small" />
              </div>
            </div>

            <div class="ablation-presets">
              <span class="preset-title">快捷预设：</span>
              <button
                type="button"
                class="preset-chip"
                :class="{ active: ablationCode === 'A7' }"
                @click="store.setAblationPreset(true, true, true)"
              >
                A7 完整
              </button>
              <button
                type="button"
                class="preset-chip"
                :class="{ active: ablationCode === 'A0' }"
                @click="store.setAblationPreset(false, false, false)"
              >
                A0 基线
              </button>
              <button
                type="button"
                class="preset-chip"
                :class="{ active: ablationCode === 'A4' }"
                @click="store.setAblationPreset(true, true, false)"
              >
                A4 无修正
              </button>
              <button
                type="button"
                class="preset-chip"
                :class="{ active: ablationCode === 'A6' }"
                @click="store.setAblationPreset(false, true, true)"
              >
                A6 全Schema
              </button>
            </div>
          </div>
        </el-popover>
        <div class="user-box">
          <span class="user-role mono">{{ store.user.role }}</span>
          <span class="user-name">{{ store.user.displayName }}</span>
          <button type="button" class="link-btn" @click="goLogin">切换账号</button>
        </div>
      </div>
    </header>

    <!-- Main Workbench Frame -->
    <div class="workspace-frame">
      <!-- Dedicated Left Data Context Sidebar: Target DB Card + Schema Explorer Card -->
      <aside class="sidebar">
        <!-- Zone 1: Target Read-Only Database -->
        <section class="zone-card">
          <div class="zone-head">
            <span class="zone-title">
              <span class="zone-dot blue" />
              目标业务数据库
            </span>
            <span class="ro-badge">
              <span class="ro-dot" />
              RO 只读
            </span>
          </div>

          <el-select
            :model-value="store.activeDatabaseId"
            size="default"
            style="width: 100%"
            @update:model-value="handleDbChange"
          >
            <el-option
              v-for="db in store.databases"
              :key="db.id"
              :label="`${db.dbName} (${db.dbType})`"
              :value="db.id"
            />
          </el-select>

          <template v-if="store.activeDatabase">
            <div class="snap-row">
              <span class="snap-label">快照</span>
              <el-tooltip
                :content="store.activeDatabase.activeSnapshot"
                placement="top"
                :show-after="200"
              >
                <span class="snap-val mono">{{ store.activeDatabase.activeSnapshot }}</span>
              </el-tooltip>
              <button
                type="button"
                class="snap-copy-btn"
                title="复制完整快照版本号"
                @click="copySnapshot(store.activeDatabase.activeSnapshot)"
              >
                <svg
                  width="12"
                  height="12"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="2"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                >
                  <rect x="9" y="9" width="13" height="13" rx="2" ry="2" />
                  <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1" />
                </svg>
              </button>
            </div>

            <div class="db-stats">
              <div class="db-stat-box">
                <span class="db-stat-k">数据表</span>
                <span class="db-stat-v mono">{{ store.activeDatabase.tableCount }} 张</span>
              </div>
              <div class="db-stat-box">
                <span class="db-stat-k">总记录</span>
                <span class="db-stat-v mono">{{ totalRowsFormatted }}</span>
              </div>
            </div>
          </template>
        </section>

        <!-- Zone 2: Schema Structure Browser (Style A: Architectural Stone Minimalist) -->
        <section class="schema-zone" aria-label="Schema 结构浏览器">
          <div class="schema-head">
            <span class="schema-title">Schema 结构浏览器</span>
            <button
              v-if="allTables.length"
              type="button"
              class="mini-action-btn"
              @click="toggleExpandAll"
            >
              {{ isAnyExpanded ? '全部收起' : '全部展开' }}
            </button>
          </div>

          <div class="schema-search">
            <svg
              class="search-icon"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linecap="round"
              stroke-linejoin="round"
              aria-hidden="true"
            >
              <circle cx="11" cy="11" r="8" />
              <line x1="21" y1="21" x2="16.65" y2="16.65" />
            </svg>
            <input
              v-model="schemaKeyword"
              type="text"
              class="schema-search-input"
              placeholder="搜索表名或字段..."
              aria-label="搜索表名或字段"
            />
            <button
              v-if="schemaKeyword"
              type="button"
              class="search-clear-btn"
              title="清空搜索"
              @click="schemaKeyword = ''"
            >
              ×
            </button>
          </div>

          <div v-if="filteredTables.length" class="schema-tree">
            <div
              v-for="table in filteredTables"
              :key="table.id"
              class="tbl-node"
              :class="{ expanded: isTableExpanded(table.tableName) }"
            >
              <button
                type="button"
                class="tbl-head"
                :aria-expanded="isTableExpanded(table.tableName)"
                @click="toggleTable(table.tableName)"
              >
                <span class="tbl-head-left">
                  <svg
                    class="tbl-chevron"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2.2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    aria-hidden="true"
                  >
                    <polyline points="9 18 15 12 9 6" />
                  </svg>
                  <span
                    class="tbl-names"
                    :title="`${table.tableName} (${table.displayName} · 约 ${table.rowCountApprox} 行)`"
                  >
                    <span class="tbl-en mono">{{ table.tableName }}</span>
                    <span class="tbl-cn">{{ table.displayName }}</span>
                  </span>
                </span>
              </button>

              <div v-show="isTableExpanded(table.tableName)" class="tbl-cols">
                <div
                  v-for="col in table.columns"
                  :key="col.id"
                  class="col-row"
                  :title="`${col.columnName} (${shortType(col.dataType)}) · ${col.displayName}${col.businessDesc ? ' · ' + col.businessDesc : ''}${col.foreignKeyRef ? ' · 外键关联 ' + col.foreignKeyRef : ''}`"
                >
                  <span class="col-name mono">{{ col.columnName }}</span>
                  <span v-if="col.isPrimaryKey || col.foreignKeyRef" class="col-right">
                    <span v-if="col.isPrimaryKey" class="key-badge key-pk mono">PK</span>
                    <span
                      v-if="col.foreignKeyRef"
                      class="key-badge key-fk mono"
                      :title="`外键关联 ${col.foreignKeyRef}`"
                    >
                      FK
                    </span>
                  </span>
                </div>
              </div>
            </div>
          </div>

          <div v-else-if="allTables.length" class="schema-empty">
            未找到匹配「{{ schemaKeyword }}」的表或字段
          </div>
        </section>
      </aside>

      <!-- Active Page View -->
      <div class="content-slot">
        <RouterView />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, RouterView, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAppStore } from '@/stores/appStore'
import { apiService } from '@/api/service'

const store = useAppStore()
const router = useRouter()
const isMock = apiService.isMockMode()

const navItems: Array<{ to: string; label: string; icon: 'query' | 'metadata' | 'knowledge' | 'history' }> = [
  { to: '/query', label: '自然语言查询', icon: 'query' },
  { to: '/metadata', label: '元数据与规则', icon: 'metadata' },
  { to: '/knowledge', label: '示例库与快照', icon: 'knowledge' },
  { to: '/history', label: '历史与审计', icon: 'history' }
]

const expandedTables = ref<Set<string>>(new Set(['colleges', 'students', 'customers', 'orders']))
const schemaKeyword = ref('')

const allTables = computed(() => store.activeSchema?.tables ?? [])

const ablationCode = computed(() => {
  const { enableSchemaRetrieval: s, enableExampleRetrieval: e, enableRepair: r } = store.ablationFlags
  if (!s && !e && !r) return 'A0'
  if (s && !e && !r) return 'A1'
  if (!s && e && !r) return 'A2'
  if (!s && !e && r) return 'A3'
  if (s && e && !r) return 'A4'
  if (s && !e && r) return 'A5'
  if (!s && e && r) return 'A6'
  return 'A7'
})

const totalRowsFormatted = computed(() => {
  const tables = allTables.value
  if (tables.length > 0) {
    const sum = tables.reduce((acc, t) => acc + (t.rowCountApprox || 0), 0)
    return sum.toLocaleString()
  }
  return store.activeDatabase?.rowCountHint ?? '-'
})

const filteredTables = computed(() => {
  const kw = schemaKeyword.value.trim().toLowerCase()
  if (!kw) return allTables.value
  return allTables.value.filter(t => {
    if (t.tableName.toLowerCase().includes(kw) || t.displayName.toLowerCase().includes(kw)) {
      return true
    }
    return t.columns.some(
      c => c.columnName.toLowerCase().includes(kw) || c.displayName.toLowerCase().includes(kw)
    )
  })
})

const isAnyExpanded = computed(() =>
  allTables.value.some(t => expandedTables.value.has(t.tableName))
)

function isTableExpanded(tableName: string): boolean {
  if (schemaKeyword.value.trim()) {
    return true
  }
  return expandedTables.value.has(tableName)
}

function toggleTable(tableName: string): void {
  const next = new Set(expandedTables.value)
  if (next.has(tableName)) {
    next.delete(tableName)
  } else {
    next.add(tableName)
  }
  expandedTables.value = next
}

function toggleExpandAll(): void {
  if (isAnyExpanded.value) {
    expandedTables.value = new Set()
  } else {
    expandedTables.value = new Set(allTables.value.map(t => t.tableName))
  }
}

function shortType(rawType: string): string {
  const upper = (rawType || '').toUpperCase()
  if (upper.startsWith('INT')) return 'INT'
  if (upper.includes('CHAR') || upper.includes('TEXT') || upper.includes('CLOB')) return 'TEXT'
  if (upper.includes('REAL') || upper.includes('FLOAT') || upper.includes('DOUBLE') || upper.includes('DEC')) {
    return 'NUM'
  }
  return upper.slice(0, 4) || 'VAL'
}

async function copySnapshot(tag: string): Promise<void> {
  if (!tag) return
  try {
    await navigator.clipboard.writeText(tag)
    ElMessage.success('快照版本号已复制')
  } catch {
    ElMessage.info(tag)
  }
}

async function handleDbChange(dbId: number): Promise<void> {
  schemaKeyword.value = ''
  await store.selectDatabase(dbId)
}

function goLogin(): void {
  router.push('/login')
}

onMounted(async () => {
  if (!store.databases.length) {
    await store.initWorkspace()
  }
})
</script>

<style scoped>
.layout-root {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

/* ===== Topbar: Brand | Centered Primary Nav | Context & Account ===== */
.topbar {
  height: 56px;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border);
  padding: 0 20px;
  display: grid;
  grid-template-columns: auto 1fr auto;
  align-items: center;
  gap: 18px;
  position: sticky;
  top: 0;
  z-index: 30;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.03);
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.brand-mark {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  background: var(--ink-primary);
  color: #ffffff;
  display: grid;
  place-items: center;
  font-size: 12px;
  font-weight: 700;
  flex-shrink: 0;
}

.brand-name {
  font-weight: 700;
  font-size: 14.5px;
  letter-spacing: -0.01em;
  white-space: nowrap;
}

.mode-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.mode-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.mode-badge.mock {
  background: var(--accent-soft);
  color: var(--accent);
  border: 1px solid var(--accent-border);
}

.mode-badge.live {
  background: var(--emerald-bg);
  color: var(--emerald);
  border: 1px solid var(--emerald-border);
}

/* Centered Segmented Primary Navigation */
.top-nav {
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 0;
}

.top-nav-track {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  padding: 3px;
  border-radius: 10px;
  max-width: 100%;
  overflow-x: auto;
}

.top-nav-item {
  text-decoration: none;
  color: var(--ink-secondary);
  padding: 6px 14px;
  border-radius: 7px;
  font-size: 13px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  white-space: nowrap;
  transition: all 0.14s ease;
}

.top-nav-item:hover {
  color: var(--ink-primary);
  background: rgba(255, 255, 255, 0.55);
}

.top-nav-item.active {
  background: var(--bg-surface);
  color: var(--accent);
  font-weight: 700;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.08), 0 0 0 1px rgba(29, 78, 216, 0.12);
}

.nav-icon {
  width: 15px;
  height: 15px;
  color: var(--ink-muted);
  flex-shrink: 0;
}

.top-nav-item.active .nav-icon {
  color: var(--accent);
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}

.ablation-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--ink-secondary);
  padding: 4px 10px;
  border-radius: 6px;
  white-space: nowrap;
  cursor: pointer;
  transition: all 0.14s ease;
}

.ablation-pill:hover {
  border-color: var(--accent-border);
  color: var(--accent);
  background: var(--accent-soft);
}

.ablation-pill.custom {
  background: var(--amber-bg);
  border-color: var(--amber-border);
  color: #92400E;
}

.pill-sep {
  opacity: 0.45;
}

.pill-caret {
  font-size: 10px;
  opacity: 0.7;
  margin-left: 1px;
}

.ablation-pop {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ablation-pop-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--border);
}

.ablation-pop-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}

.ablation-pop-sub {
  font-size: 11.5px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.ablation-code-badge {
  font-size: 11.5px;
  font-weight: 700;
  background: #EFF6FF;
  color: var(--accent);
  padding: 2px 8px;
  border-radius: 5px;
}

.ablation-switch-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ablation-switch-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
}

.ablation-sw-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-primary);
}

.ablation-sw-desc {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 1px;
}

.ablation-presets {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  padding-top: 8px;
  border-top: 1px dashed var(--border);
}

.preset-title {
  font-size: 11px;
  color: var(--ink-muted);
}

.preset-chip {
  border: 1px solid var(--border);
  background: var(--bg-canvas);
  color: var(--ink-secondary);
  border-radius: 999px;
  padding: 2px 8px;
  font-size: 11px;
  cursor: pointer;
  font-family: inherit;
}

.preset-chip:hover {
  border-color: var(--accent-border);
  color: var(--accent);
}

.preset-chip.active {
  background: var(--accent);
  border-color: var(--accent);
  color: #ffffff;
}

.user-box {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-left: 10px;
  border-left: 1px solid var(--border);
}

.user-role {
  font-size: 10.5px;
  font-weight: 700;
  background: #EFF6FF;
  color: var(--accent);
  padding: 2px 6px;
  border-radius: 4px;
}

.user-name {
  color: var(--ink-primary);
  font-weight: 500;
  white-space: nowrap;
}

.link-btn {
  border: 1px solid var(--border-strong);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  border-radius: 6px;
  padding: 4px 9px;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.link-btn:hover {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

/* ===== Main Frame ===== */
.workspace-frame {
  flex: 1;
  display: grid;
  grid-template-columns: 268px minmax(0, 1fr);
}

/* ===== Left Sidebar: Dedicated Data Context Cards ===== */
.sidebar {
  background: #F8FAFC;
  border-right: 1px solid var(--border);
  padding: 14px 12px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  position: sticky;
  top: 56px;
  height: calc(100vh - 56px);
  overflow: hidden;
  min-width: 0;
}

.zone-card {
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 11px;
  display: flex;
  flex-direction: column;
  gap: 9px;
  min-width: 0;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.03);
}

.schema-zone {
  flex: 1;
  min-height: 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 2px 4px;
  border-top: 1px solid var(--border);
  background: transparent;
}

.schema-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 0 2px;
}

.schema-title {
  font-size: 13px;
  font-weight: 700;
  color: #111315;
  letter-spacing: -0.01em;
}

.zone-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.zone-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-primary);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.zone-dot {
  width: 6px;
  height: 6px;
  border-radius: 2px;
  flex-shrink: 0;
}

.zone-dot.blue {
  background: var(--accent);
}

.zone-dot.green {
  background: var(--emerald);
}

.ro-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--emerald-bg);
  color: var(--emerald);
  border: 1px solid var(--emerald-border);
  white-space: nowrap;
}

.ro-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--emerald);
}

/* Overflow-Safe Snapshot Pill */
.snap-row {
  display: flex;
  align-items: center;
  gap: 6px;
  background: var(--bg-canvas);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 4px 6px 4px 8px;
  min-width: 0;
}

.snap-label {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--ink-muted);
  flex-shrink: 0;
}

.snap-val {
  font-size: 11px;
  color: var(--ink-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
  flex: 1;
}

.snap-copy-btn {
  width: 20px;
  height: 20px;
  border-radius: 4px;
  border: none;
  background: transparent;
  color: var(--ink-muted);
  display: grid;
  place-items: center;
  cursor: pointer;
  flex-shrink: 0;
  padding: 0;
}

.snap-copy-btn:hover {
  background: var(--bg-subtle);
  color: var(--accent);
}

/* Two-column Compact Stats */
.db-stats {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.db-stat-box {
  background: var(--bg-canvas);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 5px 8px;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px;
  min-width: 0;
}

.db-stat-k {
  font-size: 10.5px;
  color: var(--ink-muted);
  white-space: nowrap;
}

.db-stat-v {
  font-size: 12px;
  font-weight: 700;
  color: var(--ink-primary);
  white-space: nowrap;
}

/* Schema Explorer (Style A: Architectural Stone Minimalist) */
.mini-action-btn {
  border: none;
  background: transparent;
  color: var(--ink-muted);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  padding: 2px 5px;
  border-radius: 4px;
  transition: color 160ms cubic-bezier(0.22, 1, 0.36, 1), background-color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}

.mini-action-btn:hover {
  color: var(--accent);
  background: rgba(29, 78, 216, 0.06);
}

.schema-search {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  background: #FFFFFF;
  border: 1px solid #DDE2E8;
  border-radius: 6px;
  padding: 0 9px;
  color: #8A94A3;
  flex-shrink: 0;
  transition: border-color 160ms cubic-bezier(0.22, 1, 0.36, 1), box-shadow 160ms cubic-bezier(0.22, 1, 0.36, 1);
}

.schema-search:focus-within {
  border-color: var(--accent);
  box-shadow: 0 0 0 2px rgba(29, 78, 216, 0.08);
}

.search-icon {
  width: 13px;
  height: 13px;
  flex-shrink: 0;
}

.schema-search-input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  outline: none;
  font-size: 12.5px;
  color: #111315;
  font-family: inherit;
}

.schema-search-input::placeholder {
  color: #8A94A3;
}

.search-clear-btn {
  border: none;
  background: transparent;
  color: var(--ink-muted);
  cursor: pointer;
  font-size: 14px;
  line-height: 1;
  padding: 0 2px;
}

.search-clear-btn:hover {
  color: #111315;
}

.schema-tree {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-right: 2px;
}

.schema-tree::-webkit-scrollbar {
  width: 4px;
}

.schema-tree::-webkit-scrollbar-thumb {
  background: #CBD5E1;
  border-radius: 999px;
}

.tbl-node {
  flex-shrink: 0;
}

.tbl-head {
  width: 100%;
  border: none;
  background: transparent;
  padding: 6px 6px;
  border-radius: 6px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: #111315;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: background-color 150ms cubic-bezier(0.22, 1, 0.36, 1);
}

.tbl-head:hover {
  background: rgba(15, 23, 42, 0.045);
}

.tbl-head-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.tbl-chevron {
  width: 12px;
  height: 12px;
  color: #64748B;
  flex-shrink: 0;
  transition: transform 160ms cubic-bezier(0.22, 1, 0.36, 1), color 160ms cubic-bezier(0.22, 1, 0.36, 1);
}

.tbl-node.expanded .tbl-chevron {
  transform: rotate(90deg);
  color: #111315;
}

.tbl-names {
  display: flex;
  align-items: baseline;
  gap: 5px;
  min-width: 0;
  overflow: hidden;
}

.tbl-en {
  font-weight: 600;
  font-size: 12.5px;
  color: #111315;
  white-space: nowrap;
}

.tbl-cn {
  font-weight: 400;
  color: #4B5563;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tbl-cols {
  padding: 2px 0 6px 20px;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.col-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 4px 6px;
  border-radius: 5px;
  font-size: 12px;
  color: #1F2937;
  transition: background-color 140ms cubic-bezier(0.22, 1, 0.36, 1), color 140ms cubic-bezier(0.22, 1, 0.36, 1);
}

.col-row:hover {
  background: rgba(15, 23, 42, 0.045);
  color: #111315;
}

.col-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
  font-size: 12px;
}

.col-right {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.key-badge {
  font-size: 10px;
  padding: 1px 6px;
  border-radius: 4px;
  font-weight: 600;
  line-height: 15px;
  letter-spacing: 0.02em;
}

.key-pk,
.key-fk {
  background: #E5E8EC;
  color: #374151;
}

.schema-empty {
  font-size: 12px;
  color: var(--ink-muted);
  text-align: center;
  padding: 18px 8px;
}

@media (prefers-reduced-motion: reduce) {
  .mini-action-btn,
  .schema-search,
  .tbl-head,
  .tbl-chevron,
  .col-row {
    transition: none;
  }
}

.content-slot {
  min-width: 0;
}

@media (max-width: 1260px) {
  .top-nav-item {
    padding: 6px 10px;
    font-size: 12.5px;
  }
  .ablation-pill {
    display: none;
  }
}

@media (max-width: 980px) {
  .topbar {
    height: auto;
    padding: 10px 14px;
    grid-template-columns: 1fr auto;
    gap: 10px;
  }
  .top-nav {
    grid-column: 1 / -1;
    order: 3;
    justify-content: flex-start;
  }
  .workspace-frame {
    grid-template-columns: 1fr;
  }
  .sidebar {
    position: static;
    height: auto;
    border-right: none;
    border-bottom: 1px solid var(--border);
  }
}
</style>
