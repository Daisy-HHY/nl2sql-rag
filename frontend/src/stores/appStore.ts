import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import type { DatabaseInfo, DatabaseSchemaTree, QueryExecutionResponse, UserProfile } from '@/types/api'
import { apiService } from '@/api/service'
import { MOCK_QUERY_RESPONSES } from '@/mock/demoData'

export const useAppStore = defineStore('app', () => {
  const token = ref<string>(localStorage.getItem('nl2sql_token') || 'mock-jwt-token-nl2sql-2026')
  const user = ref<UserProfile>({
    id: 1,
    username: 'admin',
    displayName: '系统管理员（演示）',
    role: 'ADMIN'
  })

  const databases = ref<DatabaseInfo[]>([])
  const activeDatabaseId = ref<number>(1)
  const activeSchema = ref<DatabaseSchemaTree | null>(null)
  const currentQuery = ref<QueryExecutionResponse>(MOCK_QUERY_RESPONSES.success_bar)
  const isQueryRunning = ref(false)

  // Research ablation badges (for workspace transparency, synced with backend eval options later)
  const ablationFlags = ref({
    enableSchemaRetrieval: true,
    enableExampleRetrieval: true,
    enableRepair: true
  })

  const activeDatabase = computed(
    () => databases.value.find(d => d.id === activeDatabaseId.value) ?? databases.value[0] ?? null
  )

  async function initWorkspace(): Promise<void> {
    databases.value = await apiService.listDatabases()
    await selectDatabase(activeDatabaseId.value)
  }

  async function selectDatabase(dbId: number): Promise<void> {
    activeDatabaseId.value = dbId
    activeSchema.value = await apiService.getDatabaseSchema(dbId)
  }

  async function executeQuestion(question: string): Promise<void> {
    if (!question.trim()) return
    isQueryRunning.value = true
    try {
      currentQuery.value = await apiService.runQuery(activeDatabaseId.value, question)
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
    initWorkspace,
    selectDatabase,
    executeQuestion,
    setAuth,
    logout
  }
})
