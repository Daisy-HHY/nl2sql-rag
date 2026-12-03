<template>
  <div class="layout-root">
    <!-- Top Utility Bar -->
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark mono">SQL</div>
        <span class="brand-name">NL2SQL RAG 精密数据工作台</span>
        <span class="mode-badge" :class="isMock ? 'mock' : 'live'">
          {{ isMock ? 'Mock 联调预览' : '实时后端连接' }}
        </span>
      </div>

      <div class="topbar-right">
        <span class="tech-pill mono">Java 21 · Spring Boot 3 · PostgreSQL 16 · Lucene · JSqlParser</span>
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
      <!-- Left Navigation + Read-Only Schema Explorer -->
      <aside class="sidebar">
        <nav class="nav-section">
          <div class="nav-label">功能模块</div>
          <RouterLink
            v-for="item in navItems"
            :key="item.to"
            :to="item.to"
            class="nav-link"
            active-class="active"
          >
            <span>{{ item.label }}</span>
            <span class="mono nav-shortcut">{{ item.tag }}</span>
          </RouterLink>
        </nav>

        <section class="nav-section">
          <div class="nav-label">目标业务数据库（只读）</div>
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
          <div v-if="store.activeDatabase" class="db-meta">
            <div>快照：<span class="mono">{{ store.activeDatabase.activeSnapshot }}</span></div>
            <div>规模：{{ store.activeDatabase.rowCountHint }}</div>
          </div>
        </section>

        <section class="nav-section schema-section">
          <div class="nav-label">Schema 结构浏览器</div>
          <div v-if="store.activeSchema" class="schema-tree">
            <div
              v-for="table in store.activeSchema.tables"
              :key="table.id"
              class="tbl-node"
            >
              <button
                type="button"
                class="tbl-head"
                @click="toggleTable(table.tableName)"
              >
                <span>
                  <strong>{{ table.tableName }}</strong>
                  <span class="tbl-cn"> {{ table.displayName }}</span>
                </span>
                <span class="mono tbl-cnt">{{ table.rowCountApprox }}</span>
              </button>
              <div v-show="expandedTables.has(table.tableName)" class="tbl-cols">
                <div
                  v-for="col in table.columns"
                  :key="col.id"
                  class="col-row mono"
                >
                  <span class="col-name" :title="`${col.displayName} · ${col.businessDesc}`">
                    {{ col.columnName }}
                  </span>
                  <span class="col-badges">
                    <span v-if="col.isPrimaryKey" class="key-badge key-pk">PK</span>
                    <span v-if="col.foreignKeyRef" class="key-badge key-fk" :title="col.foreignKeyRef">FK</span>
                  </span>
                </div>
              </div>
            </div>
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
import { onMounted, ref } from 'vue'
import { RouterLink, RouterView, useRouter } from 'vue-router'
import { useAppStore } from '@/stores/appStore'
import { apiService } from '@/api/service'

const store = useAppStore()
const router = useRouter()
const isMock = apiService.isMockMode()

const navItems = [
  { to: '/query', label: '自然语言查询工作台', tag: '核心' },
  { to: '/metadata', label: '元数据与业务规则', tag: 'Schema' },
  { to: '/knowledge', label: '示例库与索引快照', tag: 'RAG' },
  { to: '/history', label: '查询历史与修正轨迹', tag: '审计' }
]

const expandedTables = ref<Set<string>>(new Set(['colleges', 'students', 'customers', 'orders']))

function toggleTable(tableName: string): void {
  const next = new Set(expandedTables.value)
  if (next.has(tableName)) {
    next.delete(tableName)
  } else {
    next.add(tableName)
  }
  expandedTables.value = next
}

async function handleDbChange(dbId: number): Promise<void> {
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

.topbar {
  height: 52px;
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border);
  padding: 0 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  position: sticky;
  top: 0;
  z-index: 30;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
}

.brand-mark {
  width: 28px;
  height: 28px;
  border-radius: 7px;
  background: var(--ink-primary);
  color: #ffffff;
  display: grid;
  place-items: center;
  font-size: 12px;
  font-weight: 700;
}

.brand-name {
  font-weight: 700;
  font-size: 14.5px;
  letter-spacing: -0.01em;
}

.mode-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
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

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}

.tech-pill,
.ablation-pill {
  font-size: 11.5px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--ink-secondary);
  padding: 3px 9px;
  border-radius: 6px;
}

.user-box {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-left: 8px;
  border-left: 1px solid var(--border);
}

.user-role {
  font-size: 10.5px;
  font-weight: 700;
  background: #EFF6FF;
  color: var(--accent);
  padding: 1px 6px;
  border-radius: 4px;
}

.user-name {
  color: var(--ink-primary);
  font-weight: 500;
}

.link-btn {
  border: 1px solid var(--border-strong);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  border-radius: 6px;
  padding: 3px 9px;
  font-size: 12px;
  cursor: pointer;
}

.link-btn:hover {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

.workspace-frame {
  flex: 1;
  display: grid;
  grid-template-columns: 256px minmax(0, 1fr);
}

.sidebar {
  background: var(--bg-surface);
  border-right: 1px solid var(--border);
  padding: 14px 12px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.nav-section {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.nav-label {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  color: var(--ink-muted);
  padding: 2px 6px;
}

.nav-link {
  text-decoration: none;
  color: var(--ink-secondary);
  padding: 8px 10px;
  border-radius: 7px;
  font-size: 13px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  transition: all 0.14s ease;
}

.nav-link:hover {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

.nav-link.active {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.nav-shortcut {
  font-size: 10.5px;
  color: var(--ink-muted);
}

.nav-link.active .nav-shortcut {
  color: var(--accent);
}

.db-meta {
  font-size: 11.5px;
  color: var(--ink-muted);
  padding: 4px 4px 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.schema-section {
  flex: 1;
  min-height: 0;
}

.schema-tree {
  display: flex;
  flex-direction: column;
  gap: 6px;
  overflow-y: auto;
}

.tbl-node {
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--bg-canvas);
  overflow: hidden;
}

.tbl-head {
  width: 100%;
  border: none;
  background: transparent;
  padding: 7px 9px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12.5px;
  color: var(--ink-primary);
  cursor: pointer;
  font-family: inherit;
}

.tbl-cn {
  font-weight: 400;
  color: var(--ink-muted);
  font-size: 11.5px;
}

.tbl-cnt {
  font-size: 11px;
  color: var(--ink-muted);
}

.tbl-cols {
  border-top: 1px solid var(--border);
  background: var(--bg-surface);
  padding: 5px 9px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.col-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 11.5px;
  color: var(--ink-secondary);
}

.col-badges {
  display: inline-flex;
  gap: 3px;
}

.key-badge {
  font-size: 9.5px;
  padding: 0 4px;
  border-radius: 3px;
  font-weight: 700;
}

.key-pk {
  background: #FEF3C7;
  color: #92400E;
}

.key-fk {
  background: #DBEAFE;
  color: #1E40AF;
}

.content-slot {
  min-width: 0;
}

@media (max-width: 1180px) {
  .tech-pill {
    display: none;
  }
}

@media (max-width: 900px) {
  .workspace-frame {
    grid-template-columns: 1fr;
  }
  .sidebar {
    border-right: none;
    border-bottom: 1px solid var(--border);
  }
}
</style>
