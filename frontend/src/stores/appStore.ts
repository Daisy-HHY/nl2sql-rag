import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import type {
  DatabaseInfo,
  DatabaseSchemaTree,
  QueryAblationFlags,
  QueryExecutionResponse,
  UserProfile
} from '@/types/api'
import { apiService } from '@/api/service'

export const useAppStore = defineStore('app', () => {
  const storedToken = localStorage.getItem('nl2sql_token')
  const initialToken = apiService.isMockMode()
    ? storedToken || 'mock-jwt-token-nl2sql-2026'
    : storedToken && storedToken !== 'mock-jwt-token-nl2sql-2026'
      ? storedToken
      : ''
  const token = ref<string>(initialToken)
  const user = ref<UserProfile>({
    id: 1,
    username: 'admin',
    displayName: '系统管理员',
    role: 'ADMIN'
  })

  const databases = ref<DatabaseInfo[]>([])
  const activeDatabaseId = ref<number>(1)
  const activeSchema = ref<DatabaseSchemaTree | null>(null)
  const currentQuery = ref<QueryExecutionResponse | null>(null)
  const isQueryRunning = ref(false)

  // Interactive S / E / R ablation controls passed to POST /api/v1/queries
  const ablationFlags = ref<QueryAblationFlags>({
    enableSchemaRetrieval: true,
    enableExampleRetrieval: true,
    enableRepair: true
  })

  function setAblationPreset(s: boolean, e: boolean, r: boolean): void {
    ablationFlags.value = {
      enableSchemaRetrieval: s,
      enableExampleRetrieval: e,
      enableRepair: r
    }
  }

  const activeDatabase = computed(
    () => databases.value.find(d => d.id === activeDatabaseId.value) ?? databases.value[0] ?? null
  )

  async function initWorkspace(): Promise<void> {
    if (!apiService.isMockMode() && token.value) {
      user.value = await apiService.fetchMe()
    }
    databases.value = await apiService.listDatabases()
    if (databases.value.length > 0) {
      const targetId = databases.value.some(d => d.id === activeDatabaseId.value)
        ? activeDatabaseId.value
        : databases.value[0].id
      await selectDatabase(targetId)
    }
  }

  async function selectDatabase(dbId: number): Promise<void> {
    if (activeDatabaseId.value !== dbId) {
      currentQuery.value = null
    }
    activeDatabaseId.value = dbId
    activeSchema.value = await apiService.getDatabaseSchema(dbId)
  }

  async function executeQuestion(question: string): Promise<void> {
    if (!question.trim()) return
    isQueryRunning.value = true
    try {
      currentQuery.value = await apiService.runQuery(
        activeDatabaseId.value,
        question,
        ablationFlags.value
      )
    } finally {
      isQueryRunning.value = false
    }
  }

  function setAuth(nextToken: string, nextUser: UserProfile): void {
    token.value = nextToken
    user.value = nextUser
    localStorage.setItem('nl2sql_token', nextToken)
  }

  function logout(): void {
    token.value = ''
    localStorage.removeItem('nl2sql_token')
  }

  return {
    token,
    user,
    databases,
    activeDatabaseId,
    activeDatabase,
    activeSchema,
    currentQuery,
    isQueryRunning,
    ablationFlags,
    setAblationPreset,
    initWorkspace,
    selectDatabase,
    executeQuestion,
    setAuth,
    logout
  }
})
