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
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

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

  async runQuery(databaseId: number, question: string): Promise<QueryExecutionResponse> {
    if (USE_MOCK) {
      await sleep(220)
      const matched = matchMockScenario(question)
      const db = MOCK_DATABASES.find(d => d.id === databaseId) ?? MOCK_DATABASES[0]
      return { ...matched, databaseId: db.id, databaseName: db.dbName }
    }
    const { data } = await http.post<ApiResult<QueryExecutionResponse>>('/queries', {
      databaseId,
      question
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
