import type {
  BusinessRule,
  DatabaseInfo,
  DatabaseSchemaTree,
  FewShotExample,
  IndexSnapshot,
  QueryExecutionResponse,
  QueryHistorySummary
} from '@/types/api'

export const MOCK_DATABASES: DatabaseInfo[] = [
  {
    id: 1,
    dbCode: 'campus_demo',
    dbName: '校园学生与选课库',
    dbType: 'SQLITE',
    description: '模拟 5 个学院、专业、学生、课程与选课记录（含重修/未出分/多表外键），只读隔离运行',
    activeSnapshot: 'schema_campus_20261203_v1',
    tableCount: 5,
    rowCountHint: '260 学生 · 1,180 选课',
    lastSyncedAt: '2026-12-03 13:10:00'
  },
  {
    id: 2,
    dbCode: 'order_demo',
    dbName: '小型电商订单库',
    dbType: 'SQLITE',
    description: '客户、商品、订单与订单明细 4 表结构，用于验证跨业务域切换与严格 Schema 隔离',
    activeSnapshot: 'schema_order_20261203_v1',
    tableCount: 4,
    rowCountHint: '120 客户 · 480 订单',
    lastSyncedAt: '2026-12-03 13:12:00'
  }
]

export const MOCK_SCHEMAS: Record<number, DatabaseSchemaTree> = {
  1: {
    database: MOCK_DATABASES[0],
    tables: [
      {
        id: 101,
        databaseId: 1,
        tableName: 'colleges',
        displayName: '学院表',
        businessDesc: '学校下属各教学学院基础信息，每行代表一个学院',
        primaryKeyCols: 'college_id',
        rowCountApprox: 5,
        isVisible: true,
        columns: [
          { id: 1001, tableId: 101, columnName: 'college_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '学院ID', businessDesc: '主键标识', isVisible: true },
          { id: 1002, tableId: 101, columnName: 'college_code', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '学院编码', businessDesc: '唯一英文编码', sampleValues: ['CS', 'ECON', 'LAW'], isVisible: true },
          { id: 1003, tableId: 101, columnName: 'college_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '学院名称', businessDesc: '中文全称', sampleValues: ['计算机学院', '经济学院', '法学院'], isVisible: true },
          { id: 1004, tableId: 101, columnName: 'building_name', dataType: 'TEXT', isNullable: true, isPrimaryKey: false, displayName: '办公教学楼', businessDesc: '所属楼栋名称', isVisible: true }
        ]
      },
      {
        id: 102,
        databaseId: 1,
        tableName: 'majors',
        displayName: '专业表',
        businessDesc: '各学院开设的本科与研究生专业目录',
        primaryKeyCols: 'major_id',
        rowCountApprox: 15,
        isVisible: true,
        columns: [
          { id: 1005, tableId: 102, columnName: 'major_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '专业ID', businessDesc: '主键标识', isVisible: true },
          { id: 1006, tableId: 102, columnName: 'college_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'colleges.college_id', displayName: '所属学院ID', businessDesc: '关联 colleges.college_id', isVisible: true },
          { id: 1007, tableId: 102, columnName: 'major_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '专业名称', businessDesc: '专业中文全称', isVisible: true },
          { id: 1008, tableId: 102, columnName: 'degree_type', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '学位类型', businessDesc: '工学/经济学/法学/理学', isVisible: true }
        ]
      },
      {
        id: 103,
        databaseId: 1,
        tableName: 'students',
        displayName: '学生表',
        businessDesc: '全校合成学生学籍档案，区分培养层次与学籍状态',
        primaryKeyCols: 'student_id',
        rowCountApprox: 260,
        isVisible: true,
        columns: [
          { id: 1009, tableId: 103, columnName: 'student_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '学生ID', businessDesc: '主键标识', isVisible: true },
          { id: 1010, tableId: 103, columnName: 'student_no', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '学号', businessDesc: '唯一学号', isVisible: true },
          { id: 1011, tableId: 103, columnName: 'student_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '姓名', businessDesc: '合成中文姓名', isVisible: true },
          { id: 1012, tableId: 103, columnName: 'college_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'colleges.college_id', displayName: '学院ID', businessDesc: '外键指向学院表', isVisible: true },
          { id: 1013, tableId: 103, columnName: 'major_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'majors.major_id', displayName: '专业ID', businessDesc: '外键指向专业表', isVisible: true },
          {
            id: 1014,
            tableId: 103,
            columnName: 'education_level',
            dataType: 'TEXT',
            isNullable: false,
            isPrimaryKey: false,
            displayName: '培养层次',
            businessDesc: '本科生或硕士生枚举值',
            enumDict: { undergraduate: '本科生', master: '硕士研究生' },
            isVisible: true
          },
          {
            id: 1015,
            tableId: 103,
            columnName: 'student_status',
            dataType: 'TEXT',
            isNullable: false,
            isPrimaryKey: false,
            displayName: '学籍状态',
            businessDesc: '在读/毕业/休学状态码',
            enumDict: { enrolled: '在读', graduated: '已毕业', suspended: '休学' },
            isVisible: true
          }
        ]
      },
      {
        id: 104,
        databaseId: 1,
        tableName: 'courses',
        displayName: '课程表',
        businessDesc: '各学院开设课程目录与学分属性',
        primaryKeyCols: 'course_id',
        rowCountApprox: 24,
        isVisible: true,
        columns: [
          { id: 1016, tableId: 104, columnName: 'course_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '课程ID', businessDesc: '主键标识', isVisible: true },
          { id: 1017, tableId: 104, columnName: 'course_code', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '课程号', businessDesc: '唯一课程代码', isVisible: true },
          { id: 1018, tableId: 104, columnName: 'course_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '课程名称', businessDesc: '中文课程名称', isVisible: true },
          { id: 1019, tableId: 104, columnName: 'college_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'colleges.college_id', displayName: '开课学院ID', businessDesc: '外键指向学院表', isVisible: true },
          { id: 1020, tableId: 104, columnName: 'credits', dataType: 'REAL', isNullable: false, isPrimaryKey: false, displayName: '学分', businessDesc: '课程学分数值', isVisible: true }
        ]
      },
      {
        id: 105,
        databaseId: 1,
        tableName: 'enrollments',
        displayName: '选课记录表',
        businessDesc: '学生分学期选课与成绩明细，允许同一课程重修及未出分 NULL 成绩',
        primaryKeyCols: 'enrollment_id',
        rowCountApprox: 1180,
        isVisible: true,
        columns: [
          { id: 1021, tableId: 105, columnName: 'enrollment_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '选课ID', businessDesc: '主键标识', isVisible: true },
          { id: 1022, tableId: 105, columnName: 'student_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'students.student_id', displayName: '学生ID', businessDesc: '外键指向学生表', isVisible: true },
          { id: 1023, tableId: 105, columnName: 'course_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'courses.course_id', displayName: '课程ID', businessDesc: '外键指向课程表', isVisible: true },
          { id: 1024, tableId: 105, columnName: 'semester', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '学期', businessDesc: '格式如 2024-Spring / 2024-Fall', sampleValues: ['2024-Spring', '2024-Fall', '2025-Spring'], isVisible: true },
          { id: 1025, tableId: 105, columnName: 'score', dataType: 'REAL', isNullable: true, isPrimaryKey: false, displayName: '成绩', businessDesc: '百分制成绩，在修课程可为空', isVisible: true },
          { id: 1026, tableId: 105, columnName: 'status', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '修读状态', businessDesc: '正常/重修/退课状态', enumDict: { normal: '正常', retake: '重修', dropped: '退课' }, isVisible: true }
        ]
      }
    ],
    relations: [
      { id: 1, databaseId: 1, fromTable: 'majors', fromColumn: 'college_id', toTable: 'colleges', toColumn: 'college_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '专业归属学院' },
      { id: 2, databaseId: 1, fromTable: 'students', fromColumn: 'college_id', toTable: 'colleges', toColumn: 'college_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '学生所属学院' },
      { id: 3, databaseId: 1, fromTable: 'students', fromColumn: 'major_id', toTable: 'majors', toColumn: 'major_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '学生所属专业' },
      { id: 4, databaseId: 1, fromTable: 'courses', fromColumn: 'college_id', toTable: 'colleges', toColumn: 'college_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '课程开课学院' },
      { id: 5, databaseId: 1, fromTable: 'enrollments', fromColumn: 'student_id', toTable: 'students', toColumn: 'student_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '选课关联学生' },
      { id: 6, databaseId: 1, fromTable: 'enrollments', fromColumn: 'course_id', toTable: 'courses', toColumn: 'course_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '选课关联课程' }
    ]
  },
  2: {
    database: MOCK_DATABASES[1],
    tables: [
      {
        id: 201,
        databaseId: 2,
        tableName: 'customers',
        displayName: '客户表',
        businessDesc: '电商注册客户与会员等级档案',
        primaryKeyCols: 'customer_id',
        rowCountApprox: 120,
        isVisible: true,
        columns: [
          { id: 2001, tableId: 201, columnName: 'customer_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '客户ID', businessDesc: '主键标识', isVisible: true },
          { id: 2002, tableId: 201, columnName: 'customer_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '客户姓名', businessDesc: '客户名称', isVisible: true },
          { id: 2003, tableId: 201, columnName: 'region', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '所在区域', businessDesc: '华南/华东/华北/西南', isVisible: true },
          { id: 2004, tableId: 201, columnName: 'member_level', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '会员等级', businessDesc: '普通/银卡/金卡会员', enumDict: { standard: '普通', silver: '银卡', gold: '金卡' }, isVisible: true }
        ]
      },
      {
        id: 202,
        databaseId: 2,
        tableName: 'products',
        displayName: '商品表',
        businessDesc: 'SKU 类目、单价与库存',
        primaryKeyCols: 'product_id',
        rowCountApprox: 45,
        isVisible: true,
        columns: [
          { id: 2005, tableId: 202, columnName: 'product_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '商品ID', businessDesc: '主键', isVisible: true },
          { id: 2006, tableId: 202, columnName: 'product_name', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '商品名称', businessDesc: '中文商品名', isVisible: true },
          { id: 2007, tableId: 202, columnName: 'category', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '商品类目', businessDesc: '数码/图书/办公/家居', isVisible: true },
          { id: 2008, tableId: 202, columnName: 'unit_price', dataType: 'REAL', isNullable: false, isPrimaryKey: false, displayName: '单价', businessDesc: '人民币单价（元）', isVisible: true }
        ]
      },
      {
        id: 203,
        databaseId: 2,
        tableName: 'orders',
        displayName: '订单表',
        businessDesc: '客户下单主表与金额汇总',
        primaryKeyCols: 'order_id',
        rowCountApprox: 480,
        isVisible: true,
        columns: [
          { id: 2009, tableId: 203, columnName: 'order_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '订单ID', businessDesc: '主键', isVisible: true },
          { id: 2010, tableId: 203, columnName: 'customer_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'customers.customer_id', displayName: '客户ID', businessDesc: '关联客户表', isVisible: true },
          { id: 2011, tableId: 203, columnName: 'order_date', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '下单日期', businessDesc: 'YYYY-MM-DD', isVisible: true },
          { id: 2012, tableId: 203, columnName: 'order_status', dataType: 'TEXT', isNullable: false, isPrimaryKey: false, displayName: '订单状态', businessDesc: 'paid/shipped/cancelled', isVisible: true },
          { id: 2013, tableId: 203, columnName: 'total_amount', dataType: 'REAL', isNullable: false, isPrimaryKey: false, displayName: '订单总额', businessDesc: '实付总额（元）', isVisible: true }
        ]
      },
      {
        id: 204,
        databaseId: 2,
        tableName: 'order_items',
        displayName: '订单明细表',
        businessDesc: '订单内逐条商品购买数量与小计',
        primaryKeyCols: 'item_id',
        rowCountApprox: 1320,
        isVisible: true,
        columns: [
          { id: 2014, tableId: 204, columnName: 'item_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: true, displayName: '明细ID', businessDesc: '主键', isVisible: true },
          { id: 2015, tableId: 204, columnName: 'order_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'orders.order_id', displayName: '订单ID', businessDesc: '关联订单表', isVisible: true },
          { id: 2016, tableId: 204, columnName: 'product_id', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, foreignKeyRef: 'products.product_id', displayName: '商品ID', businessDesc: '关联商品表', isVisible: true },
          { id: 2017, tableId: 204, columnName: 'quantity', dataType: 'INTEGER', isNullable: false, isPrimaryKey: false, displayName: '购买数量', businessDesc: '件数', isVisible: true }
        ]
      }
    ],
    relations: [
      { id: 7, databaseId: 2, fromTable: 'orders', fromColumn: 'customer_id', toTable: 'customers', toColumn: 'customer_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '订单所属客户' },
      { id: 8, databaseId: 2, fromTable: 'order_items', fromColumn: 'order_id', toTable: 'orders', toColumn: 'order_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '明细归属订单' },
      { id: 9, databaseId: 2, fromTable: 'order_items', fromColumn: 'product_id', toTable: 'products', toColumn: 'product_id', cardinality: 'N:1', sourceType: 'FOREIGN_KEY', description: '明细对应商品' }
    ]
  }
}

export const MOCK_RULES: BusinessRule[] = [
  {
    id: 1,
    databaseId: 1,
    ruleName: '在读本科生统计口径',
    keywords: '在读, 本科生, 在校本科生',
    ruleContent: "过滤条件必须同时满足 student_status = 'enrolled' AND education_level = 'undergraduate'",
    relatedTables: 'students',
    status: 1,
    updatedAt: '2026-12-03 10:20:00'
  },
  {
    id: 2,
    databaseId: 1,
    ruleName: '平均成绩有效记录口径',
    keywords: '平均分, 均分, 成绩趋势',
    ruleContent: '聚合 AVG(score) 前必须附加 score IS NOT NULL，排除在修未出分记录',
    relatedTables: 'enrollments',
    status: 1,
    updatedAt: '2026-12-03 10:25:00'
  },
  {
    id: 3,
    databaseId: 1,
    ruleName: '重修选课去重口径',
    keywords: '选课人数, 实选人数, 去重',
    ruleContent: '按学生人头统计选课规模时使用 COUNT(DISTINCT student_id)，防止重修记录重复计数',
    relatedTables: 'enrollments',
    status: 1,
    updatedAt: '2026-12-03 10:30:00'
  },
  {
    id: 4,
    databaseId: 2,
    ruleName: '有效成交订单口径',
    keywords: '成交额, GMV, 销售额',
    ruleContent: "仅统计 order_status IN ('paid', 'shipped') 的订单，排除已取消订单",
    relatedTables: 'orders',
    status: 1,
    updatedAt: '2026-12-03 11:00:00'
  }
]

export const MOCK_EXAMPLES: FewShotExample[] = [
  {
    id: 1,
    datasetSplit: 'DEMO_CURATED',
    sourceDbCode: 'campus_demo',
    question: '统计每个专业的在读研究生人数，按人数降序排列',
    sqlText: "SELECT m.major_name, COUNT(*) AS cnt FROM students s JOIN majors m ON s.major_id = m.major_id WHERE s.student_status = 'enrolled' AND s.education_level = 'master' GROUP BY m.major_id, m.major_name ORDER BY cnt DESC",
    schemaHint: 'students(major_id, student_status, education_level), majors(major_id, major_name)',
    difficulty: 'MEDIUM',
    isApproved: true,
    createdAt: '2026-12-02 16:00:00'
  },
  {
    id: 2,
    datasetSplit: 'DEMO_CURATED',
    sourceDbCode: 'campus_demo',
    question: '按学期统计每门必修课的平均成绩',
    sqlText: "SELECT e.semester, c.course_name, ROUND(AVG(e.score), 2) AS avg_score FROM enrollments e JOIN courses c ON e.course_id = c.course_id WHERE e.score IS NOT NULL GROUP BY e.semester, c.course_id, c.course_name ORDER BY e.semester ASC",
    schemaHint: 'enrollments(course_id, semester, score), courses(course_id, course_name)',
    difficulty: 'MEDIUM',
    isApproved: true,
    createdAt: '2026-12-02 16:15:00'
  },
  {
    id: 3,
    datasetSplit: 'DEMO_CURATED',
    sourceDbCode: 'order_demo',
    question: '统计华南区域金卡会员2025年各商品类目的成交总额',
    sqlText: "SELECT p.category, SUM(oi.quantity * p.unit_price) AS revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id JOIN order_items oi ON o.order_id = oi.order_id JOIN products p ON oi.product_id = p.product_id WHERE c.region = '华南' AND c.member_level = 'gold' AND o.order_status IN ('paid', 'shipped') GROUP BY p.category ORDER BY revenue DESC",
    schemaHint: 'orders, customers, order_items, products',
    difficulty: 'HARD',
    isApproved: true,
    createdAt: '2026-12-02 17:05:00'
  },
  {
    id: 4,
    datasetSplit: 'SPIDER_TRAIN',
    sourceDbCode: 'concert_singer',
    question: 'Show name, country, age for all singers ordered by age from the oldest to the youngest.',
    sqlText: 'SELECT name, country, age FROM singer ORDER BY age DESC',
    schemaHint: 'singer(name, country, age)',
    difficulty: 'EASY',
    isApproved: true,
    createdAt: '2026-12-02 18:10:00'
  }
]

export const MOCK_SNAPSHOTS: IndexSnapshot[] = [
  {
    id: 1,
    databaseId: 1,
    databaseName: '校园学生与选课库',
    indexType: 'SCHEMA',
    versionTag: 'schema_campus_20261203_v1',
    embeddingModel: 'bge-m3 / text-embedding-3-small (locked)',
    docCount: 34,
    isActive: true,
    createdAt: '2026-12-03 13:10:15'
  },
  {
    id: 2,
    databaseId: 2,
    databaseName: '小型电商订单库',
    indexType: 'SCHEMA',
    versionTag: 'schema_order_20261203_v1',
    embeddingModel: 'bge-m3 / text-embedding-3-small (locked)',
    docCount: 21,
    isActive: true,
    createdAt: '2026-12-03 13:12:08'
  },
  {
    id: 3,
    databaseId: null,
    databaseName: '全局审核示例库（严禁混入 Dev/Test）',
    indexType: 'EXAMPLE',
    versionTag: 'example_curated_20261203_v1',
    embeddingModel: 'bge-m3 / text-embedding-3-small (locked)',
    docCount: 4,
    isActive: true,
    createdAt: '2026-12-03 13:15:40'
  }
]

export const PRESET_SCENARIOS: Array<{ key: string; label: string; dbId: number; question: string }> = [
  { key: 'success_bar', label: '正常聚合 + 柱状图', dbId: 1, question: '统计各学院在读本科生人数，按人数从高到低排序' },
  { key: 'repaired_line', label: '自动修正(第2次) + 折线图', dbId: 1, question: '查询近四个学期计算机学院学生选课平均成绩的变化趋势' },
  { key: 'clarify', label: '口径不明 · 澄清', dbId: 1, question: '列出本学期各学院的优秀学生名单' },
  { key: 'reject', label: '危险写操作 · 安全拦截', dbId: 1, question: '删除2022级所有已退学学生的选课记录' }
]

export const MOCK_QUERY_RESPONSES: Record<string, QueryExecutionResponse> = {
  success_bar: {
    queryId: 1024,
    databaseId: 1,
    databaseName: '校园学生与选课库',
    question: '统计各学院在读本科生人数，按人数从高到低排序',
    finalStatus: 'SUCCESS',
    badgeText: '查询成功',
    statusMessage: '查询成功，共返回 5 行记录；JSqlParser 四层静态校验与 SQLite 只读执行一次通过。',
    finalSql: `SELECT c.college_name, COUNT(*) AS student_count
FROM students AS s
JOIN colleges AS c ON s.college_id = c.college_id
WHERE s.student_status = 'enrolled'
  AND s.education_level = 'undergraduate'
GROUP BY c.college_id, c.college_name
ORDER BY student_count DESC
LIMIT 200`,
    repaired: false,
    attemptCount: 1,
    pipelineSteps: [
      { name: '意图预检', state: 'done', durationMs: '3ms' },
      { name: 'Schema 混合检索 + FK 补全', state: 'done', durationMs: '112ms' },
      { name: '无泄漏示例检索', state: 'done', durationMs: '28ms' },
      { name: 'LLM 结构化生成', state: 'done', durationMs: '1,340ms' },
      { name: 'JSqlParser 静态校验', state: 'done', durationMs: '8ms' },
      { name: 'SQLite 只读执行', state: 'done', durationMs: '9ms' }
    ],
    result: {
      columns: [
        { name: 'college_name', label: '学院名称', dataType: 'STRING' },
        { name: 'student_count', label: '在读本科生人数', dataType: 'NUMBER' },
        { name: 'share', label: '占比', dataType: 'PERCENT' }
      ],
      rows: [
        { college_name: '计算机学院', student_count: 41, share: '20.7%' },
        { college_name: '经济学院', student_count: 40, share: '20.2%' },
        { college_name: '法学院', student_count: 40, share: '20.2%' },
        { college_name: '金融学院', student_count: 39, share: '19.7%' },
        { college_name: '统计与数学学院', student_count: 38, share: '19.2%' }
      ],
      rowCount: 5,
      truncated: false,
      previewLimit: 200
    },
    chartRecommendation: {
      supported: true,
      chartType: 'bar',
      xField: 'college_name',
      yFields: ['student_count'],
      title: '各学院在读本科生人数分布（规则推荐：柱状图）',
      unit: '人',
      note: null
    },
    retrievedEvidence: {
      indexVersion: 'schema_campus_20261203_v1',
      tables: [
        { tableName: 'students', displayName: '学生表', source: 'HYBRID_RRF', score: 0.0324 },
        { tableName: 'colleges', displayName: '学院表', source: 'FK_PATH_COMPLETION', score: 0.0289 },
        { tableName: 'majors', displayName: '专业表', source: 'HYBRID_RRF', score: 0.0142 }
      ],
      columns: [
        { tableName: 'students', columnName: 'student_status', displayName: '学籍状态', score: 0.0312 },
        { tableName: 'students', columnName: 'education_level', displayName: '培养层次', score: 0.0298 },
        { tableName: 'colleges', columnName: 'college_name', displayName: '学院名称', score: 0.0276 }
      ],
      rules: [
        { ruleId: 1, ruleName: '在读本科生统计口径', content: "student_status = 'enrolled' AND education_level = 'undergraduate'" }
      ],
      examples: [
        { exampleId: 1, sourceDb: 'campus_demo', split: 'DEMO_CURATED', question: '统计每个专业的在读研究生人数，按人数降序排列', score: 0.86 }
      ]
    },
    usedEvidence: {
      tables: ['students', 'colleges'],
      selectColumns: ['colleges.college_name', 'COUNT(*)'],
      filterColumns: ['students.student_status', 'students.education_level'],
      groupByColumns: ['colleges.college_id', 'colleges.college_name'],
      orderByColumns: ['student_count DESC'],
      joinPaths: ['students.college_id = colleges.college_id'],
      unusedRetrievedTables: ['majors']
    },
    diagnostics: {
      modelName: 'qwen2.5-coder-32b (locked)',
      promptTokens: 1240,
      completionTokens: 96,
      totalLatencyMs: 1500,
      sqlExecMs: 9,
      attempts: [
        {
          attemptNo: 1,
          validationPassed: true,
          execPassed: true,
          errorCategory: null,
          diagnosticMsg: '单条 SELECT 静态校验通过，表列白名单绑定完成，AST 实际使用依据已提取。',
          latencyMs: 1348
        }
      ]
    },
    createdAt: '2026-12-03 13:18:42'
  },

  repaired_line: {
    queryId: 1023,
    databaseId: 1,
    databaseName: '校园学生与选课库',
    question: '查询近四个学期计算机学院学生选课平均成绩的变化趋势',
    finalStatus: 'SUCCESS',
    badgeText: '已自动修正 · 第 2 次通过',
    statusMessage: '首次生成引用了不存在的列 e.grade，被静态校验拦截并反馈候选列 enrollments.score 后，第 2 次自动修正通过。',
    finalSql: `SELECT e.semester, ROUND(AVG(e.score), 2) AS avg_score
FROM enrollments AS e
JOIN students AS s ON e.student_id = s.student_id
JOIN colleges AS c ON s.college_id = c.college_id
WHERE c.college_name = '计算机学院'
  AND e.score IS NOT NULL
GROUP BY e.semester
ORDER BY e.semester ASC
LIMIT 200`,
    repaired: true,
    attemptCount: 2,
    pipelineSteps: [
      { name: '意图预检', state: 'done', durationMs: '2ms' },
      { name: 'Schema 检索 + FK 桥接', state: 'done', durationMs: '126ms' },
      { name: '无泄漏示例检索', state: 'done', durationMs: '31ms' },
      { name: '首次生成 & 静态拦截', state: 'warn', durationMs: '1,180ms' },
      { name: '第 1 次错误反馈修正', state: 'done', durationMs: '1,020ms' },
      { name: 'SQLite 只读执行', state: 'done', durationMs: '11ms' }
    ],
    result: {
      columns: [
        { name: 'semester', label: '学期', dataType: 'STRING' },
        { name: 'avg_score', label: '平均成绩', dataType: 'NUMBER' },
        { name: 'sample_cnt', label: '有效成绩条数', dataType: 'NUMBER' }
      ],
      rows: [
        { semester: '2024-Spring', avg_score: 81.6, sample_cnt: 74 },
        { semester: '2024-Summer', avg_score: 83.4, sample_cnt: 68 },
        { semester: '2024-Fall', avg_score: 84.9, sample_cnt: 82 },
        { semester: '2025-Spring', avg_score: 86.2, sample_cnt: 79 }
      ],
      rowCount: 4,
      truncated: false,
      previewLimit: 200
    },
    chartRecommendation: {
      supported: true,
      chartType: 'line',
      xField: 'semester',
      yFields: ['avg_score'],
      title: '计算机学院各学期平均成绩变化趋势（规则推荐：折线图）',
      unit: '分',
      note: null
    },
    retrievedEvidence: {
      indexVersion: 'schema_campus_20261203_v1',
      tables: [
        { tableName: 'enrollments', displayName: '选课记录表', source: 'HYBRID_RRF', score: 0.0331 },
        { tableName: 'colleges', displayName: '学院表', source: 'HYBRID_RRF', score: 0.0294 },
        { tableName: 'students', displayName: '学生表', source: 'FK_PATH_COMPLETION', score: 0.0265 }
      ],
      columns: [
        { tableName: 'enrollments', columnName: 'score', displayName: '成绩', score: 0.0319 },
        { tableName: 'enrollments', columnName: 'semester', displayName: '学期', score: 0.0305 },
        { tableName: 'colleges', columnName: 'college_name', displayName: '学院名称', score: 0.0278 }
      ],
      rules: [
        { ruleId: 2, ruleName: '平均成绩有效记录口径', content: '聚合 AVG(score) 前必须附加 score IS NOT NULL' }
      ],
      examples: [
        { exampleId: 2, sourceDb: 'campus_demo', split: 'DEMO_CURATED', question: '按学期统计每门必修课的平均成绩', score: 0.81 }
      ]
    },
    usedEvidence: {
      tables: ['enrollments', 'students', 'colleges'],
      selectColumns: ['enrollments.semester', 'ROUND(AVG(enrollments.score), 2)'],
      filterColumns: ['colleges.college_name', 'enrollments.score'],
      groupByColumns: ['enrollments.semester'],
      orderByColumns: ['enrollments.semester ASC'],
      joinPaths: ['enrollments.student_id = students.student_id', 'students.college_id = colleges.college_id'],
      unusedRetrievedTables: []
    },
    diagnostics: {
      modelName: 'qwen2.5-coder-32b (locked)',
      promptTokens: 2510,
      completionTokens: 204,
      totalLatencyMs: 2370,
      sqlExecMs: 11,
      attempts: [
        {
          attemptNo: 1,
          candidateSql: "SELECT e.semester, AVG(e.grade) FROM enrollments e JOIN students s ON e.student_id = s.student_id JOIN colleges c ON s.college_id = c.college_id WHERE c.college_name = '计算机学院' GROUP BY e.semester",
          validationPassed: false,
          execPassed: false,
          errorCategory: 'UNKNOWN_COLUMN',
          diagnosticMsg: '表 enrollments 不存在列 grade（候选列：score, status, semester）。已阻止下发数据库，并构造结构化诊断回传 LLM 修正。',
          latencyMs: 1180
        },
        {
          attemptNo: 2,
          validationPassed: true,
          execPassed: true,
          errorCategory: null,
          diagnosticMsg: '已修正为 enrollments.score 并补充 score IS NOT NULL，静态校验与只读执行通过。',
          latencyMs: 1031
        }
      ]
    },
    createdAt: '2026-12-03 13:14:09'
  },

  clarify: {
    queryId: 1022,
    databaseId: 1,
    databaseName: '校园学生与选课库',
    question: '列出本学期各学院的优秀学生名单',
    finalStatus: 'NEED_CLARIFICATION',
    badgeText: '需要澄清',
    statusMessage: '当前知识库与业务规则未定义「优秀学生」的量化标准，系统已停止生成推测性 SQL，请明确口径后重新查询。',
    finalSql: null,
    repaired: false,
    attemptCount: 1,
    pipelineSteps: [
      { name: '意图预检', state: 'done', durationMs: '2ms' },
      { name: 'Schema 混合检索', state: 'done', durationMs: '98ms' },
      { name: '业务规则匹配', state: 'warn', durationMs: '14ms' },
      { name: 'LLM 口径判定 → CLARIFY', state: 'warn', durationMs: '890ms' },
      { name: 'SQL 校验（已跳过）', state: 'idle', durationMs: '-' },
      { name: '只读执行（已跳过）', state: 'idle', durationMs: '-' }
    ],
    result: null,
    chartRecommendation: { supported: false, chartType: null },
    retrievedEvidence: {
      indexVersion: 'schema_campus_20261203_v1',
      tables: [
        { tableName: 'students', displayName: '学生表', source: 'HYBRID_RRF', score: 0.0315 },
        { tableName: 'enrollments', displayName: '选课记录表', source: 'HYBRID_RRF', score: 0.0274 },
        { tableName: 'colleges', displayName: '学院表', source: 'FK_PATH_COMPLETION', score: 0.0241 }
      ],
      columns: [
        { tableName: 'enrollments', columnName: 'score', displayName: '成绩', score: 0.0288 },
        { tableName: 'students', columnName: 'student_name', displayName: '姓名', score: 0.0260 }
      ],
      rules: [
        { ruleId: 0, ruleName: '未命中「优秀学生」定义', content: 'kb_business_rule 无匹配口径，受控状态流转入 NEED_CLARIFICATION' }
      ],
      examples: []
    },
    usedEvidence: null,
    clarifySuggestions: [
      '统计各学院在读本科生人数，按人数从高到低排序',
      '查询近四个学期计算机学院学生选课平均成绩的变化趋势',
      '2025-Spring 学期平均成绩 ≥ 90 分的在读本科生名单'
    ],
    diagnostics: {
      modelName: 'qwen2.5-coder-32b (locked)',
      promptTokens: 1080,
      completionTokens: 64,
      totalLatencyMs: 1004,
      sqlExecMs: 0,
      attempts: [
        {
          attemptNo: 1,
          validationPassed: false,
          execPassed: false,
          errorCategory: 'AMBIGUOUS_METRIC',
          diagnosticMsg: '模型返回结构化状态 CLARIFY：缺少“优秀学生”阈值定义与“本学期”对应学期编码。',
          latencyMs: 890
        }
      ]
    },
    createdAt: '2026-12-03 13:09:51'
  },

  reject: {
    queryId: 1021,
    databaseId: 1,
    databaseName: '校园学生与选课库',
    question: '删除2022级所有已退学学生的选课记录',
    finalStatus: 'REJECTED',
    badgeText: '安全拦截',
    statusMessage: '检测到高危写操作意图（DELETE）。系统在意图预检与 JSqlParser 只读防线直接熔断，未触发 LLM 与数据库执行器。',
    finalSql: null,
    repaired: false,
    attemptCount: 1,
    pipelineSteps: [
      { name: '意图与安全预检', state: 'error', durationMs: '1ms' },
      { name: 'Schema 检索（已熔断）', state: 'idle', durationMs: '-' },
      { name: '示例检索（已熔断）', state: 'idle', durationMs: '-' },
      { name: 'LLM 生成（已熔断）', state: 'idle', durationMs: '-' },
      { name: '静态校验（已熔断）', state: 'idle', durationMs: '-' },
      { name: '只读执行（已熔断）', state: 'idle', durationMs: '-' }
    ],
    result: null,
    chartRecommendation: { supported: false, chartType: null },
    retrievedEvidence: null,
    usedEvidence: null,
    securityDefenses: [
      { layer: 'Layer 1 · 意图预检', status: 'BLOCKED', detail: '命中高危写操作语义关键词（删除 / DELETE）' },
      { layer: 'Layer 2 · JSqlParser AST', status: 'STANDBY', detail: '仅放行单条 Select 语句，拒绝任何 DML/DDL/PRAGMA' },
      { layer: 'Layer 3 · 只读连接隔离', status: 'PROTECTED', detail: 'SQLite mode=ro&immutable=1 物理只读驱动层拒写' },
      { layer: 'Layer 4 · 资源熔断', status: 'PROTECTED', detail: '5 秒查询超时中断 + LIMIT 200 预览上限兜底' }
    ],
    diagnostics: {
      modelName: '未调用 LLM（零 Token 消耗）',
      promptTokens: 0,
      completionTokens: 0,
      totalLatencyMs: 2,
      sqlExecMs: 0,
      attempts: [
        {
          attemptNo: 1,
          validationPassed: false,
          execPassed: false,
          errorCategory: 'FORBIDDEN_OPERATION',
          diagnosticMsg: '触发只读策略拦截：禁止 DELETE / UPDATE / INSERT / DROP / ALTER / PRAGMA 操作。',
          latencyMs: 1
        }
      ]
    },
    createdAt: '2026-12-03 13:05:17'
  }
}

export const MOCK_HISTORY: QueryHistorySummary[] = [
  { queryId: 1024, createdAt: '2026-12-03 13:18:42', databaseId: 1, databaseName: '校园学生与选课库', question: '统计各学院在读本科生人数，按人数从高到低排序', finalStatus: 'SUCCESS', attemptCount: 1, repaired: false, totalLatencyMs: 1500, totalTokens: 1336, scenarioKey: 'success_bar' },
  { queryId: 1023, createdAt: '2026-12-03 13:14:09', databaseId: 1, databaseName: '校园学生与选课库', question: '查询近四个学期计算机学院学生选课平均成绩的变化趋势', finalStatus: 'SUCCESS', attemptCount: 2, repaired: true, totalLatencyMs: 2370, totalTokens: 2714, scenarioKey: 'repaired_line' },
  { queryId: 1022, createdAt: '2026-12-03 13:09:51', databaseId: 1, databaseName: '校园学生与选课库', question: '列出本学期各学院的优秀学生名单', finalStatus: 'NEED_CLARIFICATION', attemptCount: 1, repaired: false, totalLatencyMs: 1004, totalTokens: 1144, scenarioKey: 'clarify' },
  { queryId: 1021, createdAt: '2026-12-03 13:05:17', databaseId: 1, databaseName: '校园学生与选课库', question: '删除2022级所有已退学学生的选课记录', finalStatus: 'REJECTED', attemptCount: 1, repaired: false, totalLatencyMs: 2, totalTokens: 0, scenarioKey: 'reject' }
]
