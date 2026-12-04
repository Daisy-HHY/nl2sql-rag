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
        <span class="ablation-pill mono">S=ON · E=ON · R≤2</span>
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

        <!-- Zone 2: Schema Structure Browser -->
        <section class="schema-zone">
          <div class="zone-head">
            <span class="zone-title">
              <span class="zone-dot green" />
              Schema 结构浏览器
            </span>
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
            >
              <circle cx="11" cy="11" r="8" />
              <line x1="21" y1="21" x2="16.65" y2="16.65" />
            </svg>
            <input
              v-model="schemaKeyword"
              type="text"
              class="schema-search-input"
              placeholder="搜索表名或字段…"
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
                @click="toggleTable(table.tableName)"
              >
                <span class="tbl-head-left">
                  <svg
                    class="tbl-chevron"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2.5"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                  >
                    <polyline points="9 18 15 12 9 6" />
                  </svg>
                  <span class="tbl-names" :title="`${table.tableName} (${table.displayName})`">
                    <span class="tbl-en mono">{{ table.tableName }}</span>
                    <span class="tbl-cn">{{ table.displayName }}</span>
                  </span>
                </span>
                <span class="mono tbl-cnt">{{ table.rowCountApprox }}</span>
              </button>

              <div v-show="isTableExpanded(table.tableName)" class="tbl-cols">
                <div
                  v-for="col in table.columns"
                  :key="col.id"
                  class="col-row mono"
                  :title="`${col.displayName}${col.businessDesc ? ' · ' + col.businessDesc : ''}`"
                >
                  <span class="col-name">{{ col.columnName }}</span>
                  <span class="col-right">
                    <span class="col-type">{{ shortType(col.dataType) }}</span>
                    <span v-if="col.isPrimaryKey" class="key-badge key-pk">PK</span>
                    <span
                      v-if="col.foreignKeyRef"
                      class="key-badge key-fk"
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
  font-size: 11.5px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--ink-secondary);
  padding: 3px 9px;
  border-radius: 6px;
  white-space: nowrap;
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

.zone-card,
.schema-zone {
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
  gap: 8px;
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

/* Schema Explorer */
.mini-action-btn {
  border: none;
  background: transparent;
  color: var(--accent);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  padding: 1px 4px;
  border-radius: 4px;
}

.mini-action-btn:hover {
  background: var(--accent-soft);
}

.schema-search {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  background: var(--bg-canvas);
  border: 1px solid var(--border);
  border-radius: 7px;
  padding: 0 8px;
  color: var(--ink-muted);
  flex-shrink: 0;
  transition: border-color 0.14s ease;
}

.schema-search:focus-within {
  border-color: var(--accent);
  background: var(--bg-surface);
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
  font-size: 12px;
  color: var(--ink-primary);
  font-family: inherit;
}

.schema-search-input::placeholder {
  color: var(--ink-muted);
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

.schema-tree {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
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
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--bg-surface);
  overflow: hidden;
  flex-shrink: 0;
}

.tbl-node.expanded {
  border-color: var(--border-strong);
}

.tbl-head {
  width: 100%;
  border: none;
  background: var(--bg-canvas);
  padding: 7px 9px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--ink-primary);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
}

.tbl-head:hover {
  background: var(--bg-subtle);
}

.tbl-head-left {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  flex: 1;
}

.tbl-chevron {
  width: 12px;
  height: 12px;
  color: var(--ink-muted);
  flex-shrink: 0;
  transition: transform 0.14s ease;
}

.tbl-node.expanded .tbl-chevron {
  transform: rotate(90deg);
  color: var(--accent);
}

.tbl-names {
  display: flex;
  align-items: baseline;
  gap: 4px;
  min-width: 0;
  overflow: hidden;
}

.tbl-en {
  font-weight: 700;
  font-size: 12px;
  white-space: nowrap;
}

.tbl-cn {
  font-weight: 400;
  color: var(--ink-muted);
  font-size: 11px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tbl-cnt {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--ink-secondary);
  background: var(--bg-surface);
  border: 1px solid var(--border);
  padding: 0 6px;
  border-radius: 999px;
  flex-shrink: 0;
}

.tbl-cols {
  border-top: 1px solid var(--border);
  background: var(--bg-surface);
  padding: 5px 8px 6px 14px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.col-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
  padding: 2px 5px 2px 8px;
  border-left: 1.5px solid #E2E8F0;
  border-radius: 0 4px 4px 0;
  font-size: 11.5px;
  color: var(--ink-secondary);
}

.col-row:hover {
  background: var(--bg-canvas);
  border-left-color: var(--accent);
  color: var(--ink-primary);
}

.col-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.col-right {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.col-type {
  font-size: 9.5px;
  color: #94A3B8;
}

.key-badge {
  font-size: 9.5px;
  padding: 0 4px;
  border-radius: 3px;
  font-weight: 700;
  line-height: 15px;
}

.key-pk {
  background: #FEF3C7;
  color: #92400E;
}

.key-fk {
  background: #DBEAFE;
  color: #1E40AF;
}

.schema-empty {
  font-size: 12px;
  color: var(--ink-muted);
  text-align: center;
  padding: 18px 8px;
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
