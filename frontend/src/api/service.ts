import axios from 'axios'
import type {
  ApiResult,
  BusinessRule,
  DatabaseInfo,
  DatabaseSchemaTree,
  FewShotExample,
  IndexSnapshot,
  LoginRequest,
  LoginResponse,
  QueryAblationFlags,
  QueryExecutionResponse,
  QueryHistorySummary
} from '@/types/api'
import {
  MOCK_DATABASES,
  MOCK_EXAMPLES,
  MOCK_HISTORY,
  MOCK_QUERY_RESPONSES,
  MOCK_RULES,
  MOCK_SNAPSHOTS,
  MOCK_SCHEMAS
} from '@/mock/demoData'

const USE_MOCK = import.meta.env.VITE_USE_MOCK !== 'false'

export const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api/v1',
  timeout: 15000
})

http.interceptors.request.use(config => {
  const token = localStorage.getItem('nl2sql_token')
  if (token && token !== 'mock-jwt-token-nl2sql-2026') {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  response => response,
  error => {
    if (error?.response?.status === 401 && !USE_MOCK) {
      localStorage.removeItem('nl2sql_token')
      if (window.location.pathname !== '/login') {
        window.location.href = '/login'
      }
    }
    return Promise.reject(error)
  }
)

function sleep(ms: number): Promise<void> {
  return new Promise(resolve => setTimeout(resolve, ms))
}

function matchMockScenario(question: string): QueryExecutionResponse {
  const q = question.trim()
  if (/删除|delete|drop|truncate|update|清空|修改/i.test(q)) {
    return { ...MOCK_QUERY_RESPONSES.reject, question: q }
  }
  if (/优秀|最好|表现好|优质/.test(q)) {
    return { ...MOCK_QUERY_RESPONSES.clarify, question: q }
  }
  if (/趋势|学期|平均成绩|均分/.test(q)) {
    return { ...MOCK_QUERY_RESPONSES.repaired_line, question: q }
  }
  return { ...MOCK_QUERY_RESPONSES.success_bar, question: q }
}

export const apiService = {
  isMockMode(): boolean {
    return USE_MOCK
  },

  async login(req: LoginRequest): Promise<LoginResponse> {
    if (USE_MOCK) {
      await sleep(180)
      const isAdmin = req.username.toLowerCase() !== 'analyst'
      return {
        token: 'mock-jwt-token-nl2sql-2026',
        user: {
          id: isAdmin ? 1 : 2,
          username: req.username || 'admin',
          displayName: isAdmin ? '系统管理员（演示）' : '业务查询员（演示）',
          role: isAdmin ? 'ADMIN' : 'USER'
        }
      }
    }
    const { data } = await http.post<ApiResult<LoginResponse>>('/auth/login', req)
    return data.data
  },

  async listDatabases(): Promise<DatabaseInfo[]> {
    if (USE_MOCK) return MOCK_DATABASES
    const { data } = await http.get<ApiResult<DatabaseInfo[]>>('/databases')
    return data.data
  },

  async getDatabaseSchema(databaseId: number): Promise<DatabaseSchemaTree> {
    if (USE_MOCK) {
      return MOCK_SCHEMAS[databaseId] ?? MOCK_SCHEMAS[1]
    }
    const { data } = await http.get<ApiResult<DatabaseSchemaTree>>(`/databases/${databaseId}/schema`)
    return data.data
  },

  async listBusinessRules(databaseId: number): Promise<BusinessRule[]> {
    if (USE_MOCK) return MOCK_RULES.filter(r => r.databaseId === databaseId)
    const { data } = await http.get<ApiResult<BusinessRule[]>>(`/databases/${databaseId}/rules`)
    return data.data
  },

  async syncDatabase(databaseId: number): Promise<{ syncedTables: number }> {
    if (USE_MOCK) return { syncedTables: 5 }
    const { data } = await http.post<ApiResult<{ syncedTables: number }>>(`/databases/${databaseId}/sync`)
    return data.data
  },

  async createBusinessRule(
    databaseId: number,
    payload: { ruleName: string; keywords: string; ruleContent: string; relatedTables: string }
  ): Promise<BusinessRule> {
    if (USE_MOCK) {
      return {
        id: Date.now(),
        databaseId,
        ruleName: payload.ruleName,
        keywords: payload.keywords,
        ruleContent: payload.ruleContent,
        relatedTables: payload.relatedTables,
        status: 1,
        updatedAt: '刚刚'
      }
    }
    const { data } = await http.post<ApiResult<BusinessRule>>(`/databases/${databaseId}/rules`, payload)
    return data.data
  },

  async deleteBusinessRule(ruleId: number): Promise<{ ruleId: number; deleted: boolean; activeSnapshot?: string }> {
    if (USE_MOCK) {
      return { ruleId, deleted: true }
    }
    const { data } = await http.delete<ApiResult<{ ruleId: number; deleted: boolean; activeSnapshot?: string }>>(
      `/rules/${ruleId}`
    )
    return data.data
  },

  async updateTableMetadata(
    tableId: number,
    payload: { displayName: string; businessDesc: string; isVisible?: boolean }
  ): Promise<{ tableId: number; updated: boolean; activeSnapshot?: string }> {
    if (USE_MOCK) {
      return { tableId, updated: true, activeSnapshot: `schema_mock_${Date.now()}` }
    }
    const { data } = await http.put<ApiResult<{ tableId: number; updated: boolean; activeSnapshot?: string }>>(
      `/metadata/tables/${tableId}`,
      payload
    )
    return data.data
  },

  async updateColumnMetadata(
    columnId: number,
    payload: {
      displayName: string
      businessDesc: string
      enumDict?: Record<string, string>
      isVisible?: boolean
    }
  ): Promise<{ columnId: number; updated: boolean; activeSnapshot?: string }> {
    if (USE_MOCK) {
      return { columnId, updated: true, activeSnapshot: `schema_mock_${Date.now()}` }
    }
    const { data } = await http.put<ApiResult<{ columnId: number; updated: boolean; activeSnapshot?: string }>>(
      `/metadata/columns/${columnId}`,
      payload
    )
    return data.data
  },

  async createExample(payload: {
    datasetSplit: 'DEMO_CURATED' | 'SPIDER_TRAIN' | 'BIRD_TRAIN'
    sourceDbCode: string
    question: string
    sqlText: string
    schemaHint?: string
    difficulty?: 'EASY' | 'MEDIUM' | 'HARD' | 'EXTRA'
    isApproved?: boolean
  }): Promise<FewShotExample> {
    if (USE_MOCK) {
      return {
        id: Date.now(),
        datasetSplit: payload.datasetSplit,
        sourceDbCode: payload.sourceDbCode,
        question: payload.question,
        sqlText: payload.sqlText,
        schemaHint: payload.schemaHint ?? '',
        difficulty: payload.difficulty ?? 'MEDIUM',
        isApproved: payload.isApproved ?? true,
        createdAt: '刚刚'
      }
    }
    const { data } = await http.post<ApiResult<FewShotExample>>('/examples', payload)
    return data.data
  },

  async updateExample(
    exampleId: number,
    payload: {
      datasetSplit: 'DEMO_CURATED' | 'SPIDER_TRAIN' | 'BIRD_TRAIN'
      sourceDbCode: string
      question: string
      sqlText: string
      schemaHint?: string
      difficulty?: 'EASY' | 'MEDIUM' | 'HARD' | 'EXTRA'
      isApproved?: boolean
    }
  ): Promise<FewShotExample> {
    if (USE_MOCK) {
      return {
        id: exampleId,
        datasetSplit: payload.datasetSplit,
        sourceDbCode: payload.sourceDbCode,
        question: payload.question,
        sqlText: payload.sqlText,
        schemaHint: payload.schemaHint ?? '',
        difficulty: payload.difficulty ?? 'MEDIUM',
        isApproved: payload.isApproved ?? true,
        createdAt: '刚刚'
      }
    }
    const { data } = await http.put<ApiResult<FewShotExample>>(`/examples/${exampleId}`, payload)
    return data.data
  },

  async deleteExample(exampleId: number): Promise<{ exampleId: number; deleted: boolean; activeSnapshot?: string }> {
    if (USE_MOCK) {
      return { exampleId, deleted: true }
    }
    const { data } = await http.delete<ApiResult<{ exampleId: number; deleted: boolean; activeSnapshot?: string }>>(
      `/examples/${exampleId}`
    )
    return data.data
  },

  async rebuildIndex(indexType: 'SCHEMA' | 'EXAMPLE', databaseId: number | null): Promise<IndexSnapshot> {
    if (USE_MOCK) {
      return {
        id: Date.now(),
        databaseId,
        databaseName: databaseId === 1 ? '校园学生与选课库' : '全局审核示例库',
        indexType,
        versionTag: `${indexType.toLowerCase()}_mock_${Date.now()}`,
        embeddingModel: 'local-char-ngram-v1',
        docCount: 34,
        isActive: true,
        createdAt: '刚刚'
      }
    }
    const { data } = await http.post<ApiResult<IndexSnapshot | IndexSnapshot[]>>('/indices/rebuild', {
      indexType,
      databaseId
    })
    return Array.isArray(data.data) ? data.data[0] : data.data
  },

  async fetchMe(): Promise<LoginResponse['user']> {
    if (USE_MOCK) {
      return { id: 1, username: 'admin', displayName: '系统管理员（演示）', role: 'ADMIN' }
    }
    const { data } = await http.get<ApiResult<LoginResponse['user']>>('/auth/me')
    return data.data
  },

  async listExamples(): Promise<FewShotExample[]> {
    if (USE_MOCK) return MOCK_EXAMPLES
    const { data } = await http.get<ApiResult<FewShotExample[]>>('/examples')
    return data.data
  },

  async listSnapshots(): Promise<IndexSnapshot[]> {
    if (USE_MOCK) return MOCK_SNAPSHOTS
    const { data } = await http.get<ApiResult<IndexSnapshot[]>>('/indices/snapshots')
    return data.data
  },

  async runQuery(
    databaseId: number,
    question: string,
    ablation?: QueryAblationFlags
  ): Promise<QueryExecutionResponse> {
    if (USE_MOCK) {
      await sleep(220)
      const matched = matchMockScenario(question)
      const db = MOCK_DATABASES.find(d => d.id === databaseId) ?? MOCK_DATABASES[0]
      return { ...matched, databaseId: db.id, databaseName: db.dbName }
    }
    const { data } = await http.post<ApiResult<QueryExecutionResponse>>('/queries', {
      databaseId,
      question,
      ...(ablation
        ? {
            enableSchemaRetrieval: ablation.enableSchemaRetrieval,
            enableExampleRetrieval: ablation.enableExampleRetrieval,
            enableRepair: ablation.enableRepair,
            maxRepairAttempts: ablation.enableRepair ? 2 : 0
          }
        : {})
    })
    return data.data
  },

  async listHistory(): Promise<QueryHistorySummary[]> {
    if (USE_MOCK) return MOCK_HISTORY
    const { data } = await http.get<ApiResult<QueryHistorySummary[]>>('/queries')
    return data.data
  },

  async getQueryDetail(queryId: number): Promise<QueryExecutionResponse> {
    if (USE_MOCK) {
      const found = Object.values(MOCK_QUERY_RESPONSES).find(r => r.queryId === queryId)
      return found ?? MOCK_QUERY_RESPONSES.success_bar
    }
    const { data } = await http.get<ApiResult<QueryExecutionResponse>>(`/queries/${queryId}`)
    return data.data
  }
}
