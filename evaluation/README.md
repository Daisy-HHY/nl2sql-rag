# NL2SQL RAG 评测与回归套件（`evaluation/`）

本目录承接 `P2-04`（60 题中文演示库回归集）与 `P2-06`（Spider 1.0 / BIRD 官方基准评测管线），直接调用 Spring Boot 3 后端 `/api/v1/eval/register-sqlite` 与 `/api/v1/eval/run-single`，保证**学术实验与线上 Web 系统共享 100% 同一套检索、JSqlParser 静态校验与反馈修正代码**。

> **学术诚信红线**：中文合成演示库（`campus_demo` / `order_demo`）成绩仅用于功能、澄清与安全拦截回归验证，严禁混入 Spider 1.0 或 BIRD 公开基准统计表；严禁将 Dev/Test 样本写入 `kb_fewshot_example`。

---

## 目录结构

```text
evaluation/
├── README.md                          # 本说明文档
├── ablation_matrix.json               # A0-A7 主消融矩阵 + RQ1/RQ2/RQ3 细粒度子消融配置
├── datasets/
│   └── chinese_regression_60.json     # 60 题中文回归集（校园 35 题 + 订单 25 题）
├── run_chinese_regression.py          # 60 题中文回归压测与 Gold SQL 校验脚本（P2-04）
├── run_benchmark.py                   # Spider 1.0 / BIRD 统一评测与官方评分桥接脚本（P2-06）
├── smoke_test_pipeline.py             # 无外网依赖的 Spider/BIRD 端到端冒烟验收脚本
└── reports/                           # 实验输出报告、manifest.json 与官方格式预测文件
```

---

## 1. 运行 60 题中文回归集（`P2-04`）

```powershell
# 1) 仅校验 44 条可执行 Gold SQL 在只读 SQLite 上 100% 合法可执行
python evaluation/run_chinese_regression.py --verify-gold-only

# 2) 运行全量 60 题（默认 A7: S=1, E=1, R=1, max_repairs=2）
python evaluation/run_chinese_regression.py

# 3) 对比消融示例（例如关闭 R 修正或切换 BM25 单路检索）
python evaluation/run_chinese_regression.py --enable-s 1 --enable-e 1 --enable-r 0
python evaluation/run_chinese_regression.py --schema-mode BM25 --enable-fk 0
```

---

## 2. 运行 Spider 1.0 / BIRD 基准评测（`P2-06` & `Phase 3`）

### 2.1 无外网冒烟验证（验证接口注册、A7 推理、EX / R-VES 与官方文件导出）
```powershell
python evaluation/smoke_test_pipeline.py
```

### 2.2 接入正式 Spider 1.0 Dev（1,034 题）
下载 Spider 1.0 数据集与官方 [test-suite-sql-eval](https://github.com/taoyds/test-suite-sql-eval) 后执行：
```powershell
python evaluation/run_benchmark.py `
  --benchmark spider `
  --dataset D:\datasets\spider\dev.json `
  --db-dir D:\datasets\spider\database `
  --config A7 `
  --register-dbs `
  --resume `
  --official-eval-script D:\datasets\test-suite-sql-eval\evaluation.py `
  --table-file D:\datasets\spider\tables.json
```

### 2.3 接入正式 BIRD Dev（支持 Evidence 固定开关与 R-VES）
```powershell
python evaluation/run_benchmark.py `
  --benchmark bird `
  --dataset D:\datasets\bird\dev.json `
  --db-dir D:\datasets\bird\dev_databases `
  --config A7 `
  --use-evidence 1 `
  --register-dbs `
  --resume
```

每次运行均在 `evaluation/reports/<run_name>/` 生成：
- `manifest.json`（含数据集 SHA-256、消融配置、模型版本、EX / EM-lite / VES / R-VES、Token 与耗时 P95、误澄清/误拒统计）
- `predictions.jsonl`（逐题断点续跑日志）
- `pred_sql.txt` / `gold_sql.txt`（Spider 官方格式）
- `predict_dev.json`（BIRD 官方格式）
