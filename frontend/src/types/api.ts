// TypeScript API contracts aligned with 方案文件/系统开发方案（SpringBoot+Vue3）.md & ADR-006

export interface ApiResult<T> {
  code: number
  message: string
  data: T
  requestId: string
  timestamp: string
}

export type UserRole = 'ADMIN' | 'USER'

export interface UserProfile {
  id: number
  username: string
  displayName: string
  role: UserRole
}

export interface LoginRequest {
  username: string
  password: string
}

export interface LoginResponse {
  token: string
  user: UserProfile
}

export interface DatabaseInfo {
  id: number
  dbCode: string
  dbName: string
  dbType: 'SQLITE' | 'POSTGRESQL' | 'MYSQL'
  description: string
  activeSnapshot: string
  tableCount: number
  rowCountHint: string
  lastSyncedAt: string
}

export interface MetaColumn {
  id: number
  tableId: number
  columnName: string
  dataType: string
  isNullable: boolean
  isPrimaryKey: boolean
  foreignKeyRef?: string
  displayName: string
  businessDesc: string
  enumDict?: Record<string, string>
  sampleValues?: string[]
  isVisible: boolean
}

export interface MetaTable {
  id: number
  databaseId: number
  tableName: string
  displayName: string
  businessDesc: string
  primaryKeyCols: string
  rowCountApprox: number
  isVisible: boolean
  columns: MetaColumn[]
}

export interface MetaRelation {
  id: number
  databaseId: number
  fromTable: string
  fromColumn: string
  toTable: string
  toColumn: string
  cardinality: '1:1' | 'N:1' | 'N:M'
  sourceType: 'FOREIGN_KEY' | 'MANUAL'
  description: string
}

export interface DatabaseSchemaTree {
  database: DatabaseInfo
  tables: MetaTable[]
  relations: MetaRelation[]
}

export interface BusinessRule {
  id: number
  databaseId: number
  ruleName: string
  keywords: string
  ruleContent: string
  relatedTables: string
  status: 0 | 1
  updatedAt: string
}

export interface FewShotExample {
  id: number
  datasetSplit: 'DEMO_CURATED' | 'SPIDER_TRAIN' | 'BIRD_TRAIN'
  sourceDbCode: string
  question: string
  sqlText: string
  schemaHint: string
  difficulty: 'EASY' | 'MEDIUM' | 'HARD' | 'EXTRA'
  isApproved: boolean
  createdAt: string
}

export interface IndexSnapshot {
  id: number
  databaseId: number | null
  databaseName: string
  indexType: 'SCHEMA' | 'EXAMPLE'
  versionTag: string
  embeddingModel: string
  docCount: number
  isActive: boolean
  createdAt: string
}

export type QueryFinalStatus = 'SUCCESS' | 'NEED_CLARIFICATION' | 'REJECTED' | 'FAILED'

export interface QueryAblationFlags {
  enableSchemaRetrieval: boolean
  enableExampleRetrieval: boolean
  enableRepair: boolean
}

export interface PipelineStep {
  name: string
  state: 'done' | 'warn' | 'error' | 'idle'
  durationMs: string
}

export interface ResultColumn {
  name: string
  label: string
  dataType: 'STRING' | 'NUMBER' | 'PERCENT' | 'DATE'
}

export interface QueryResultData {
  columns: ResultColumn[]
  rows: Record<string, string | number | null>[]
  rowCount: number
  truncated: boolean
  previewLimit: number
}

export interface ChartRecommendation {
  supported: boolean
  chartType: 'bar' | 'line' | null
  xField?: string
  yFields?: string[]
  title?: string
  unit?: string
  note?: string | null
}

export interface RetrievedTableEvidence {
  tableName: string
  displayName: string
  source: 'HYBRID_RRF' | 'FK_PATH_COMPLETION' | 'BM25' | 'VECTOR'
  score: number
}

export interface RetrievedColumnEvidence {
  tableName: string
  columnName: string
  displayName: string
  score: number
}

export interface RetrievedEvidence {
  indexVersion: string
  tables: RetrievedTableEvidence[]
  columns: RetrievedColumnEvidence[]
  rules: Array<{ ruleId: number; ruleName: string; content: string }>
  examples: Array<{ exampleId: number; sourceDb: string; split: string; question: string; score: number }>
}

export interface UsedEvidence {
  tables: string[]
  selectColumns: string[]
  filterColumns: string[]
  groupByColumns: string[]
  orderByColumns: string[]
  joinPaths: string[]
  unusedRetrievedTables: string[]
}

export interface AttemptTrace {
  attemptNo: number
  candidateSql?: string
  validationPassed: boolean
  execPassed: boolean
  errorCategory: string | null
  diagnosticMsg: string
  latencyMs: number
}

export interface SecurityDefenseLayer {
  layer: string
  status: 'BLOCKED' | 'STANDBY' | 'PROTECTED'
  detail: string
}

export interface QueryExecutionResponse {
  queryId: number
  databaseId: number
  databaseName: string
  question: string
  finalStatus: QueryFinalStatus
  badgeText: string
  statusMessage: string
  finalSql: string | null
  repaired: boolean
  attemptCount: number
  pipelineSteps: PipelineStep[]
  result: QueryResultData | null
  chartRecommendation: ChartRecommendation
  retrievedEvidence: RetrievedEvidence | null
  usedEvidence: UsedEvidence | null
  clarifySuggestions?: string[]
  securityDefenses?: SecurityDefenseLayer[]
  diagnostics: {
    modelName: string
    promptTokens: number
    completionTokens: number
    totalLatencyMs: number
    sqlExecMs: number
    attempts: AttemptTrace[]
  }
  createdAt: string
}

export interface QueryHistorySummary {
  queryId: number
  createdAt: string
  databaseId: number
  databaseName: string
  question: string
  finalStatus: QueryFinalStatus
  attemptCount: number
  repaired: boolean
  totalLatencyMs: number
  totalTokens: number
  scenarioKey?: string
}
