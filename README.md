# NL2SQL-RAG（持续完善中...）

基于检索增强生成（RAG）的自然语言数据库查询系统，采用 **Spring Boot 3 (Java 21) + Vue 3 (TypeScript) + PostgreSQL 16** 架构，集成 **Apache Lucene BM25 + 向量 RRF 混合检索**、**外键图 BFS 最短路径补全**、**JSqlParser 四层静态安全校验**、**AST 实际依据提取**与**只读目标库物理隔离执行**。

## 界面预览

### 1. 自然语言查询工作台（真实检索 + ECharts 规则图表 + RAG vs AST 双轨审计）

![自然语言查询工作台实景](docs/images/query-workbench-chart.png)

### 2. 工作台初始空态（顶栏主导航 + 左侧独立数据源与 Schema 浏览器）

![工作台初始空态](docs/images/query-workbench-idle.png)

### 3. 元数据、外键关系图与业务口径规则管理

![元数据与业务口径规则管理](docs/images/metadata-rules-manage.png)

## 技术栈

- **后端**：Java 21 (Virtual Threads) + Spring Boot 3.4.2 + Spring JDBC + JSqlParser 4.9 + Apache Lucene 9.12 + SQLite JDBC + PostgreSQL 16
- **前端**：Vue 3.5 + TypeScript (`strict: true`) + Vite 6 + Element Plus + Pinia + Vue Router + Axios + ECharts 5
- **基础设施**：Docker Compose（PostgreSQL 16 应用库，自动初始化 10 张系统表）

## 目录结构

```text
.
├── backend/                # Spring Boot 3 后端工程（校验内核、混合检索、受控工作流、只读执行器、PostgreSQL DDL 与单元测试）
├── frontend/               # Vue 3 + TypeScript 前端工程（登录、查询工作台、元数据管理、示例库与快照、历史轨迹）
├── docs/images/            # 系统运行界面截图
└── docker-compose.yml      # 本地 PostgreSQL 16 容器编排
```

## 快速开始

### 1. 启动应用数据库（PostgreSQL 16）

```bash
docker compose up -d
```

容器首次启动会自动执行 `backend/src/main/resources/sql/schema_app_pg.sql` 初始化系统表结构。

### 2. 启动后端服务

环境要求：JDK 21、Maven 3.9+。

```bash
cd backend
mvn test
mvn spring-boot:run
```

默认监听 `http://127.0.0.1:8080`。常用环境变量（均提供本地开发默认值）：

| 环境变量 | 说明 | 默认值 |
| --- | --- | --- |
| `NL2SQL_PG_URL` | PostgreSQL JDBC 连接串 | `jdbc:postgresql://127.0.0.1:5432/nl2sql_app` |
| `NL2SQL_PG_USER` | PostgreSQL 用户名 | `nl2sql` |
| `NL2SQL_PG_PASSWORD` | PostgreSQL 密码 | `nl2sql_dev_2026` |
| `NL2SQL_JWT_SECRET` | JWT 签名密钥（生产环境务必覆盖） | 本地开发占位值 |
| `NL2SQL_LLM_BASE_URL` | OpenAI 兼容模型接口地址 | `https://api.openai.com/v1` |
| `NL2SQL_LLM_API_KEY` | 模型 API Key | 空（未配置时走本地回退演示引擎） |
| `NL2SQL_LLM_CHAT_MODEL` | 对话生成模型名称 | `local-nl2sql-demo-v1` |
| `NL2SQL_LLM_EMBEDDING_MODEL` | 向量 Embedding 模型名称 | `local-char-ngram-v1` |

### 3. 启动前端服务

环境要求：Node.js 20+。

```bash
cd frontend
npm install
npm run dev
```

默认监听 `http://127.0.0.1:5173`（开发配置 `frontend/.env.development` 已默认设置 `VITE_USE_MOCK=false` 直连真实后端）。

生产构建与类型检查：

```bash
cd frontend
npm run build
```
