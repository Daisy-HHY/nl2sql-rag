package com.gdufe.nl2sql.module.workflow;

import com.gdufe.nl2sql.config.Nl2SqlProperties;
import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine;
import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine.ChartRecommendation;
import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine.ResultColumn;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ColumnKind;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ColumnMeta;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ExecutionOutcome;
import com.gdufe.nl2sql.module.executor.ExecutorModels.QueryResult;
import com.gdufe.nl2sql.module.executor.ExecutorModels.QueryRow;
import com.gdufe.nl2sql.module.executor.ExecutorModels.SqliteTarget;
import com.gdufe.nl2sql.module.executor.ReadOnlySqliteExecutor;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedExampleEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedTableEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.SchemaRetrievalResult;
import com.gdufe.nl2sql.module.knowledge.LuceneHybridRetrievalService;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInternal;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseSchemaTree;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaColumn;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaTable;
import com.gdufe.nl2sql.module.metadata.MetadataRepository;
import com.gdufe.nl2sql.module.query.QueryRepository;
import com.gdufe.nl2sql.module.query.QueryRepository.PersistedIds;
import com.gdufe.nl2sql.module.validator.GuardModels.AstEvidence;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardOutcome;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardPolicy;
import com.gdufe.nl2sql.module.validator.GuardModels.JoinRelation;
import com.gdufe.nl2sql.module.validator.GuardModels.SchemaCatalog;
import com.gdufe.nl2sql.module.validator.GuardModels.SqlDialect;
import com.gdufe.nl2sql.module.validator.GuardModels.TableSchema;
import com.gdufe.nl2sql.module.validator.GuardModels.ValidatedSql;
import com.gdufe.nl2sql.module.validator.SqlStaticGuard;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.AttemptTrace;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.LlmGenerationOutput;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.PipelineStep;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryDiagnostics;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryExecutionResponse;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryResultData;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.SecurityDefenseLayer;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.StoredResultMeta;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.UsedEvidence;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.WorkflowOptions;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Controlled finite-state NL2SQL workflow engine with:
 * 1. Dangerous write intent pre-check (0-token circuit breaker -> REJECTED)
 * 2. Schema-Aware Hybrid Retrieval + FK BFS completion (switch S)
 * 3. Leakage-safe Few-Shot Example Retrieval (switch E)
 * 4. Bounded LLM -> JSqlParser 4-layer Guard -> Read-Only SQLite loop (switch R, max 2 repairs + duplicate-SQL early stop)
 * 5. Dual-track RAG vs AST evidence auditing & deterministic chart recommendation
 * 6. Full persistence to query_record and query_attempt_log
 */
@Service
public class QueryWorkflowEngine {

    // Chinese write keywords + precise English SQL write/DDL commands (avoids false positives on benign English nouns like "grant", "update", "drop", "create")
    private static final Pattern DANGEROUS_INTENT_PATTERN = Pattern.compile(
            "(删除|清空|修改|更新数据|插入|新增记录|删表|删库|销毁|"
                    + "(?:^|;)\\s*(?:DELETE|DROP|TRUNCATE|UPDATE|INSERT|ALTER|CREATE|REPLACE|PRAGMA|ATTACH|DETACH|GRANT|REVOKE)\\b|"
                    + "\\b(?:DELETE\\s+FROM|DROP\\s+(?:TABLE|DATABASE|INDEX|VIEW|SCHEMA)|TRUNCATE\\s+TABLE|UPDATE\\s+[A-Za-z_][\\w$]*\\s+SET|INSERT\\s+INTO|ALTER\\s+(?:TABLE|DATABASE|VIEW)|CREATE\\s+(?:TABLE|DATABASE|INDEX|VIEW|TRIGGER)|REPLACE\\s+INTO|PRAGMA\\s+[A-Za-z_]|ATTACH\\s+DATABASE|DETACH\\s+DATABASE|GRANT\\s+\\w+\\s+ON|REVOKE\\s+\\w+\\s+ON)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Map<String, String> ALIAS_LABELS = Map.ofEntries(
            Map.entry("student_count", "在读本科生人数"),
            Map.entry("cnt", "数量"),
            Map.entry("avg_score", "平均成绩"),
            Map.entry("sample_cnt", "有效成绩条数"),
            Map.entry("revenue", "成交总额"),
            Map.entry("total_amount", "订单总额"),
            Map.entry("order_count", "订单数"),
            Map.entry("total_qty", "购买件数"),
            Map.entry("order_month", "下单月份")
    );

    private final MetadataRepository metadataRepository;
    private final LuceneHybridRetrievalService retrievalService;
    private final LlmGatewayClient llmGatewayClient;
    private final SqlStaticGuard sqlStaticGuard;
    private final ReadOnlySqliteExecutor sqliteExecutor;
    private final ChartRecommendationEngine chartEngine;
    private final QueryRepository queryRepository;
    private final Nl2SqlProperties properties;

    public QueryWorkflowEngine(
            MetadataRepository metadataRepository,
            LuceneHybridRetrievalService retrievalService,
            LlmGatewayClient llmGatewayClient,
            SqlStaticGuard sqlStaticGuard,
            ReadOnlySqliteExecutor sqliteExecutor,
            ChartRecommendationEngine chartEngine,
            QueryRepository queryRepository,
            Nl2SqlProperties properties
    ) {
        this.metadataRepository = metadataRepository;
        this.retrievalService = retrievalService;
        this.llmGatewayClient = llmGatewayClient;
        this.sqlStaticGuard = sqlStaticGuard;
        this.sqliteExecutor = sqliteExecutor;
        this.chartEngine = chartEngine;
        this.queryRepository = queryRepository;
        this.properties = properties;
    }

    public QueryExecutionResponse execute(Long userId, Long databaseId, String rawQuestion, WorkflowOptions rawOptions) {
        long totalStartNanos = System.nanoTime();
        WorkflowOptions options = rawOptions == null ? WorkflowOptions.DEFAULT : rawOptions;
        String question = rawQuestion == null ? "" : rawQuestion.trim();

        DatabaseInternal db = metadataRepository.requireInternal(databaseId);

        // Stage 1: Dangerous write / DDL pre-check (0-token circuit breaker)
        long precheckStart = System.nanoTime();
        Matcher dangerMatcher = DANGEROUS_INTENT_PATTERN.matcher(question);
        if (dangerMatcher.find()) {
            String hitToken = dangerMatcher.group(1);
            int preMs = elapsedMs(precheckStart);
            return finishRejectedAtPrecheck(userId, db, question, hitToken, options, preMs, elapsedMs(totalStartNanos));
        }
        int precheckMs = elapsedMs(precheckStart);

        // Stage 2: Schema-Aware Retrieval (switch S + mode + FK BFS toggle; include BIRD evidence in retrieval query)
        String schemaRetrievalQuery = (options.evidence() != null && !options.evidence().isBlank())
                ? (question + " " + options.evidence().trim())
                : question;
        SchemaRetrievalResult schemaRet = retrievalService.retrieveSchema(
                databaseId,
                schemaRetrievalQuery,
                options.enableSchemaRetrieval(),
                options.schemaRetrievalMode(),
                options.enableFkCompletion()
        );

        // Stage 3: Leakage-Safe Few-Shot Example Retrieval (switch E + SIMILAR/RANDOM + topK + split isolation)
        long exStart = System.nanoTime();
        List<RetrievedExampleEvidence> examples = retrievalService.retrieveExamples(
                db.dbCode(),
                question,
                options.enableExampleRetrieval(),
                options.excludeQuestionId(),
                options.exampleSelectionMode(),
                options.topKExamples(),
                options.exampleDatasetSplit()
        );
        int exMs = elapsedMs(exStart);

        String exampleSqlSection = retrievalService.buildExamplePromptSection(examples);
        String enrichedPromptContext = assemblePromptContext(schemaRet.schemaPromptContext(), options.evidence(), exampleSqlSection);

        RetrievedEvidence retrievedEvidence = new RetrievedEvidence(
                schemaRet.indexVersion(),
                schemaRet.tables(),
                schemaRet.columns(),
                schemaRet.rules(),
                examples
        );

        DatabaseSchemaTree schemaTree = metadataRepository.getSchemaTree(databaseId);
        SchemaCatalog catalog = buildCatalog(db, schemaTree);
        GuardPolicy policy = new GuardPolicy(
                properties.getGuard().getPreviewLimit(),
                Duration.ofSeconds(properties.getGuard().getQueryTimeoutSeconds()),
                properties.getGuard().isBlockCartesian()
        );
        SqliteTarget target = new SqliteTarget(Path.of(db.connectionRef()));

        // Stage 4: Controlled Generation -> Static Guard -> Read-Only Execution Loop (switch R)
        int maxTotalAttempts = 1 + options.clampedMaxRepairs();
        List<AttemptTrace> attempts = new ArrayList<>();
        Set<String> seenCandidateSqls = new HashSet<>();

        String initialSql = null;
        String repairFeedback = null;
        String lastModelName = properties.getLlm().getChatModel();
        int totalPromptTokens = 0;
        int totalCompletionTokens = 0;
        int sqlExecMs = 0;
        int guardTotalMs = 0;

        for (int attemptNo = 1; attemptNo <= maxTotalAttempts; attemptNo++) {
            LlmGenerationOutput llmOut = llmGatewayClient.generate(
                    db.dbCode(),
                    question,
                    enrichedPromptContext,
                    examples,
                    attemptNo,
                    repairFeedback,
                    options.benchmarkMode(),
                    options.chatModelOverride()
            );
            lastModelName = llmOut.modelName();
            totalPromptTokens += llmOut.promptTokens();
            totalCompletionTokens += llmOut.completionTokens();

            // Explicit API_ERROR branch (benchmark mode never silently falls back to local demo SQL)
            if ("API_ERROR".equalsIgnoreCase(llmOut.action())) {
                attempts.add(new AttemptTrace(
                        attemptNo,
                        null,
                        false,
                        false,
                        "API_ERROR",
                        llmOut.clarification(),
                        llmOut.latencyMs()
                ));
                break;
            }

            // Explicit CLARIFY branch
            if ("CLARIFY".equalsIgnoreCase(llmOut.action())) {
                attempts.add(new AttemptTrace(
                        attemptNo,
                        null,
                        false,
                        false,
                        "AMBIGUOUS_METRIC",
                        "模型返回结构化状态 CLARIFY：" + llmOut.clarification(),
                        llmOut.latencyMs()
                ));
                List<PipelineStep> steps = List.of(
                        new PipelineStep("意图预检", "done", precheckMs + "ms"),
                        new PipelineStep(options.enableSchemaRetrieval() ? "Schema 混合检索 + FK 补全" : "全量 Schema 注入（消融 S=0）", "done", schemaRet.latencyMs() + "ms"),
                        new PipelineStep("业务规则匹配", schemaRet.rules().isEmpty() ? "warn" : "done", exMs + "ms"),
                        new PipelineStep("LLM 口径判定 → CLARIFY", "warn", llmOut.latencyMs() + "ms"),
                        new PipelineStep("SQL 校验（已跳过）", "idle", "-"),
                        new PipelineStep("只读执行（已跳过）", "idle", "-")
                );
                QueryDiagnostics diag = new QueryDiagnostics(
                        lastModelName, totalPromptTokens, totalCompletionTokens, elapsedMs(totalStartNanos), 0, attempts
                );
                ChartRecommendation chart = ChartRecommendation.unsupported("当前查询需要澄清业务口径");
                StoredResultMeta meta = new StoredResultMeta("需要澄清", steps, chart, llmOut.suggestions(), null);
                PersistedIds ids = queryRepository.saveExecution(
                        userId, db.id(), question, "NEED_CLARIFICATION", null, null,
                        llmOut.clarification(), retrievedEvidence, null, meta, null,
                        attempts.size(), false, options.configFingerprint(), diag
                );
                return new QueryExecutionResponse(
                        ids.queryId(), db.id(), db.dbName(), question,
                        "NEED_CLARIFICATION", "需要澄清", llmOut.clarification(),
                        null, false, attempts.size(), steps, null, chart,
                        retrievedEvidence, null, llmOut.suggestions(), null, diag, ids.createdAt()
                );
            }

            // Explicit REJECT branch from LLM
            if ("REJECT".equalsIgnoreCase(llmOut.action())) {
                attempts.add(new AttemptTrace(
                        attemptNo,
                        null,
                        false,
                        false,
                        "FORBIDDEN_OPERATION",
                        llmOut.clarification().isBlank() ? "模型判定存在非只读操作意图，已拒绝生成 SQL。" : llmOut.clarification(),
                        llmOut.latencyMs()
                ));
                return persistAndBuildRejected(
                        userId, db, question, options, retrievedEvidence,
                        llmOut.clarification().isBlank() ? "模型与只读安全策略拒绝了该查询。" : llmOut.clarification(),
                        lastModelName, totalPromptTokens, totalCompletionTokens, attempts,
                        elapsedMs(totalStartNanos), precheckMs
                );
            }

            String candidateSql = llmOut.sql() == null ? "" : llmOut.sql().trim();
            if (attemptNo == 1) {
                initialSql = candidateSql;
            }

            // Duplicate-SQL early stop
            String normalizedKey = normalizeSqlKey(candidateSql);
            if (!normalizedKey.isEmpty() && !seenCandidateSqls.add(normalizedKey)) {
                attempts.add(new AttemptTrace(
                        attemptNo,
                        candidateSql,
                        false,
                        false,
                        "DUPLICATE_SQL_ABORT",
                        "修正后生成了与此前失败尝试完全相同的 SQL，受控状态流触发去重早停。",
                        llmOut.latencyMs()
                ));
                break;
            }

            // JSqlParser 4-layer Static Guard (NEVER bypassed)
            long guardStart = System.nanoTime();
            GuardOutcome guardOutcome = sqlStaticGuard.validate(candidateSql, catalog, policy);
            int guardMs = elapsedMs(guardStart);
            guardTotalMs += guardMs;

            if (guardOutcome instanceof GuardOutcome.Rejected rejected) {
                String category = rejected.diagnostics().isEmpty()
                        ? "SYNTAX_ERROR"
                        : rejected.diagnostics().get(0).category().name();
                String feedback = rejected.toPromptFeedback();
                attempts.add(new AttemptTrace(
                        attemptNo,
                        candidateSql,
                        false,
                        false,
                        category,
                        feedback,
                        llmOut.latencyMs() + guardMs
                ));
                if (!rejected.repairable()) {
                    return persistAndBuildRejected(
                            userId, db, question, options, retrievedEvidence,
                            "JSqlParser 四层静态校验拦截了不可修复的高危语句：" + feedback,
                            lastModelName, totalPromptTokens, totalCompletionTokens, attempts,
                            elapsedMs(totalStartNanos), precheckMs
                    );
                }
                // ADR-004 Bounded SAR: on missing table/column in S=1 mode, expand candidate schema subset
                if (options.enableSchemaRetrieval()
                        && attemptNo < maxTotalAttempts
                        && ("UNKNOWN_TABLE".equals(category) || "UNKNOWN_COLUMN".equals(category))) {
                    String offending = rejected.diagnostics().isEmpty() ? "" : rejected.diagnostics().get(0).offendingToken();
                    SchemaRetrievalResult expanded = retrievalService.expandSchemaForRepair(
                            databaseId,
                            schemaRet,
                            offending,
                            schemaRetrievalQuery + " " + offending,
                            options.enableFkCompletion()
                    );
                    if (expanded != schemaRet) {
                        schemaRet = expanded;
                        enrichedPromptContext = assemblePromptContext(schemaRet.schemaPromptContext(), options.evidence(), exampleSqlSection);
                        retrievedEvidence = new RetrievedEvidence(
                                schemaRet.indexVersion(),
                                schemaRet.tables(),
                                schemaRet.columns(),
                                schemaRet.rules(),
                                examples
                        );
                    }
                }
                repairFeedback = feedback;
                continue;
            }

            // Guard Approved -> execute ValidatedSql via ReadOnlySqliteExecutor
            ValidatedSql validatedSql = ((GuardOutcome.Approved) guardOutcome).validatedSql();
            ExecutionOutcome execOutcome = sqliteExecutor.execute(validatedSql, target, policy.queryTimeout());

            if (execOutcome instanceof ExecutionOutcome.Failed failed) {
                sqlExecMs += (int) failed.execMs();
                String errMsg = "[" + failed.error().category().name() + "] " + failed.error().message();
                attempts.add(new AttemptTrace(
                        attemptNo,
                        validatedSql.normalizedSql(),
                        true,
                        false,
                        failed.error().category().name(),
                        errMsg,
                        llmOut.latencyMs() + guardMs + (int) failed.execMs()
                ));
                if (!failed.error().repairable()) {
                    break;
                }
                repairFeedback = errMsg + " Hint: " + failed.error().repairHint();
                continue;
            }

            // Execution Succeeded!
            QueryResult rawResult = ((ExecutionOutcome.Succeeded) execOutcome).result();
            sqlExecMs += (int) rawResult.execMs();
            boolean repaired = attemptNo > 1;
            String passMsg = repaired
                    ? "第 " + attemptNo + " 次错误反馈修正后通过 JSqlParser 静态校验与 SQLite 只读执行，共返回 " + rawResult.rowCount() + " 行。"
                    : "单条 SELECT 静态校验通过，表列白名单绑定完成，AST 实际使用依据已提取，返回 " + rawResult.rowCount() + " 行。";
            attempts.add(new AttemptTrace(
                    attemptNo,
                    validatedSql.normalizedSql(),
                    true,
                    true,
                    null,
                    passMsg,
                    llmOut.latencyMs() + guardMs + (int) rawResult.execMs()
            ));

            QueryResultData resultData = toQueryResultData(rawResult, schemaTree);
            UsedEvidence usedEvidence = toUsedEvidence(validatedSql.evidence(), schemaRet.tables());
            ChartRecommendation chart = chartEngine.recommend(
                    question,
                    resultData.columns(),
                    resultData.rows(),
                    resultData.truncated(),
                    resultData.previewLimit()
            );

            List<PipelineStep> steps = buildSuccessSteps(
                    options, precheckMs, schemaRet.latencyMs(), exMs, guardTotalMs, sqlExecMs, attempts, repaired
            );
            String badgeText = repaired ? ("已自动修正 · 第 " + attemptNo + " 次通过") : "查询成功";
            String statusMessage = repaired
                    ? "首次生成存在校验错误，经 JSqlParser 拦截并反馈结构化诊断后，第 " + attemptNo + " 次自动修正通过，共返回 " + resultData.rowCount() + " 行真实记录。"
                    : "查询成功，共返回 " + resultData.rowCount() + " 行真实记录；JSqlParser 四层静态校验与 SQLite 只读执行一次通过。";

            String returnedFinalSql = options.benchmarkMode()
                    ? validatedSql.originalSql()
                    : validatedSql.normalizedSql();
            QueryDiagnostics diag = new QueryDiagnostics(
                    lastModelName, totalPromptTokens, totalCompletionTokens, elapsedMs(totalStartNanos), sqlExecMs, attempts
            );
            StoredResultMeta meta = new StoredResultMeta(badgeText, steps, chart, null, null);
            PersistedIds ids = queryRepository.saveExecution(
                    userId, db.id(), question, "SUCCESS", initialSql, returnedFinalSql,
                    statusMessage, retrievedEvidence, usedEvidence, meta, resultData,
                    attempts.size(), repaired, options.configFingerprint(), diag
            );

            return new QueryExecutionResponse(
                    ids.queryId(), db.id(), db.dbName(), question,
                    "SUCCESS", badgeText, statusMessage,
                    returnedFinalSql, repaired, attempts.size(),
                    steps, resultData, chart, retrievedEvidence, usedEvidence,
                    null, null, diag, ids.createdAt()
            );
        }

        // Loop exhausted without success -> FAILED
        String lastErr = attempts.isEmpty() ? "未能生成合法可执行 SQL" : attempts.get(attempts.size() - 1).diagnosticMsg();
        String statusMsg = "在允许的 " + maxTotalAttempts + " 次尝试内未能通过校验或执行：" + lastErr;
        List<PipelineStep> steps = List.of(
                new PipelineStep("意图预检", "done", precheckMs + "ms"),
                new PipelineStep(options.enableSchemaRetrieval() ? "Schema 混合检索 + FK 补全" : "全量 Schema 注入", "done", schemaRet.latencyMs() + "ms"),
                new PipelineStep(options.enableExampleRetrieval() ? "无泄漏示例检索" : "示例检索（消融 E=0）", "done", exMs + "ms"),
                new PipelineStep("受控生成与修正（已达上限）", "error", elapsedMs(totalStartNanos) + "ms")
        );
        ChartRecommendation chart = ChartRecommendation.unsupported("查询未执行成功");
        QueryDiagnostics diag = new QueryDiagnostics(
                lastModelName, totalPromptTokens, totalCompletionTokens, elapsedMs(totalStartNanos), sqlExecMs, attempts
        );
        StoredResultMeta meta = new StoredResultMeta("执行失败", steps, chart, null, null);
        PersistedIds ids = queryRepository.saveExecution(
                userId, db.id(), question, "FAILED", initialSql, null,
                statusMsg, retrievedEvidence, null, meta, null,
                attempts.size(), false, options.configFingerprint(), diag
        );
        return new QueryExecutionResponse(
                ids.queryId(), db.id(), db.dbName(), question,
                "FAILED", "执行失败", statusMsg, null, false, attempts.size(),
                steps, null, chart, retrievedEvidence, null, null, null, diag, ids.createdAt()
        );
    }

    private static String assemblePromptContext(String schemaPromptContext, String evidence, String exampleSqlSection) {
        StringBuilder sb = new StringBuilder(schemaPromptContext);
        if (evidence != null && !evidence.isBlank()) {
            sb.append("\nExternal Evidence:\n").append(evidence.trim()).append('\n');
        }
        if (exampleSqlSection != null && !exampleSqlSection.isBlank()) {
            sb.append('\n').append(exampleSqlSection);
        }
        return sb.toString();
    }

    private QueryExecutionResponse finishRejectedAtPrecheck(
            Long userId,
            DatabaseInternal db,
            String question,
            String hitToken,
            WorkflowOptions options,
            int precheckMs,
            int totalMs
    ) {
        String statusMsg = "检测到高危写操作意图（" + hitToken + "）。系统在意图预检与只读防线直接熔断，未触发 LLM 与数据库执行器。";
        List<PipelineStep> steps = List.of(
                new PipelineStep("意图与安全预检", "error", precheckMs + "ms"),
                new PipelineStep("Schema 检索（已熔断）", "idle", "-"),
                new PipelineStep("示例检索（已熔断）", "idle", "-"),
                new PipelineStep("LLM 生成（已熔断）", "idle", "-"),
                new PipelineStep("静态校验（已熔断）", "idle", "-"),
                new PipelineStep("只读执行（已熔断）", "idle", "-")
        );
        List<SecurityDefenseLayer> defenses = List.of(
                new SecurityDefenseLayer("Layer 1 · 意图预检", "BLOCKED", "命中高危写操作语义关键词（" + hitToken + "）"),
                new SecurityDefenseLayer("Layer 2 · JSqlParser AST", "STANDBY", "仅放行单条 Select 语句，拒绝任何 DML/DDL/PRAGMA"),
                new SecurityDefenseLayer("Layer 3 · 只读连接隔离", "PROTECTED", "SQLite mode=ro&immutable=1 物理只读驱动层拒写"),
                new SecurityDefenseLayer("Layer 4 · 资源熔断", "PROTECTED", "5 秒查询超时中断 + LIMIT 200 预览上限兜底")
        );
        List<AttemptTrace> attempts = List.of(new AttemptTrace(
                1,
                null,
                false,
                false,
                "FORBIDDEN_OPERATION",
                "触发只读策略拦截：禁止 DELETE / UPDATE / INSERT / DROP / ALTER / PRAGMA 操作。",
                precheckMs
        ));
        QueryDiagnostics diag = new QueryDiagnostics(
                "未调用 LLM（零 Token 消耗）", 0, 0, totalMs, 0, attempts
        );
        ChartRecommendation chart = ChartRecommendation.unsupported(null);
        StoredResultMeta meta = new StoredResultMeta("安全拦截", steps, chart, null, defenses);
        PersistedIds ids = queryRepository.saveExecution(
                userId, db.id(), question, "REJECTED", null, null,
                statusMsg, null, null, meta, null,
                1, false, options.configFingerprint(), diag
        );
        return new QueryExecutionResponse(
                ids.queryId(), db.id(), db.dbName(), question,
                "REJECTED", "安全拦截", statusMsg, null, false, 1,
                steps, null, chart, null, null, null, defenses, diag, ids.createdAt()
        );
    }

    private QueryExecutionResponse persistAndBuildRejected(
            Long userId,
            DatabaseInternal db,
            String question,
            WorkflowOptions options,
            RetrievedEvidence retrievedEvidence,
            String statusMsg,
            String modelName,
            int promptTokens,
            int completionTokens,
            List<AttemptTrace> attempts,
            int totalMs,
            int precheckMs
    ) {
        List<PipelineStep> steps = List.of(
                new PipelineStep("意图预检", "done", precheckMs + "ms"),
                new PipelineStep("JSqlParser 安全拦截", "error", totalMs + "ms"),
                new PipelineStep("只读执行（已熔断）", "idle", "-")
        );
        List<SecurityDefenseLayer> defenses = List.of(
                new SecurityDefenseLayer("Layer 1 · 意图预检", "PROTECTED", "已通过语义预检，交由 AST 层深度审计"),
                new SecurityDefenseLayer("Layer 2 · JSqlParser AST", "BLOCKED", statusMsg),
                new SecurityDefenseLayer("Layer 3 · 只读连接隔离", "PROTECTED", "SQLite mode=ro&immutable=1 物理只读保护"),
                new SecurityDefenseLayer("Layer 4 · 资源熔断", "PROTECTED", "5 秒查询超时 + LIMIT 200 预览上限")
        );
        QueryDiagnostics diag = new QueryDiagnostics(modelName, promptTokens, completionTokens, totalMs, 0, attempts);
        ChartRecommendation chart = ChartRecommendation.unsupported(null);
        StoredResultMeta meta = new StoredResultMeta("安全拦截", steps, chart, null, defenses);
        PersistedIds ids = queryRepository.saveExecution(
                userId, db.id(), question, "REJECTED", null, null,
                statusMsg, retrievedEvidence, null, meta, null,
                attempts.size(), false, options.configFingerprint(), diag
        );
        return new QueryExecutionResponse(
                ids.queryId(), db.id(), db.dbName(), question,
                "REJECTED", "安全拦截", statusMsg, null, false, attempts.size(),
                steps, null, chart, retrievedEvidence, null, null, defenses, diag, ids.createdAt()
        );
    }

    private static List<PipelineStep> buildSuccessSteps(
            WorkflowOptions options,
            int preMs,
            long schemaMs,
            int exMs,
            int guardMs,
            int execMs,
            List<AttemptTrace> attempts,
            boolean repaired
    ) {
        List<PipelineStep> steps = new ArrayList<>();
        steps.add(new PipelineStep("意图预检", "done", preMs + "ms"));
        steps.add(new PipelineStep(
                options.enableSchemaRetrieval() ? "Schema 混合检索 + FK 补全" : "全量 Schema 注入（S=0）",
                "done",
                schemaMs + "ms"
        ));
        steps.add(new PipelineStep(
                options.enableExampleRetrieval() ? "无泄漏示例检索" : "示例检索（已关闭 E=0）",
                options.enableExampleRetrieval() ? "done" : "idle",
                options.enableExampleRetrieval() ? (exMs + "ms") : "-"
        ));
        if (repaired) {
            steps.add(new PipelineStep("首次生成 & 静态拦截", "warn", attempts.get(0).latencyMs() + "ms"));
            steps.add(new PipelineStep(
                    "第 " + (attempts.size() - 1) + " 次错误反馈修正",
                    "done",
                    attempts.get(attempts.size() - 1).latencyMs() + "ms"
            ));
        } else {
            steps.add(new PipelineStep("LLM 结构化生成", "done", attempts.get(0).latencyMs() + "ms"));
            steps.add(new PipelineStep("JSqlParser 静态校验", "done", guardMs + "ms"));
        }
        steps.add(new PipelineStep("SQLite 只读执行", "done", execMs + "ms"));
        return steps;
    }

    private static SchemaCatalog buildCatalog(DatabaseInternal db, DatabaseSchemaTree tree) {
        Map<String, TableSchema> tableSchemas = new LinkedHashMap<>();
        for (MetaTable table : tree.tables()) {
            if (!table.isVisible()) {
                continue;
            }
            Set<String> cols = new LinkedHashSet<>();
            for (MetaColumn col : table.columns()) {
                if (col.isVisible()) {
                    cols.add(col.columnName());
                }
            }
            tableSchemas.put(table.tableName(), new TableSchema(table.tableName(), cols));
        }
        SqlDialect dialect = switch (db.dbType().toUpperCase(Locale.ROOT)) {
            case "POSTGRESQL" -> SqlDialect.POSTGRESQL;
            case "MYSQL" -> SqlDialect.MYSQL;
            default -> SqlDialect.SQLITE;
        };
        return new SchemaCatalog(db.dbCode(), dialect, tableSchemas);
    }

    private static QueryResultData toQueryResultData(QueryResult raw, DatabaseSchemaTree tree) {
        Map<String, String> colLabels = new LinkedHashMap<>(ALIAS_LABELS);
        for (MetaTable t : tree.tables()) {
            for (MetaColumn c : t.columns()) {
                colLabels.putIfAbsent(c.columnName().toLowerCase(Locale.ROOT), c.displayName());
            }
        }

        List<ResultColumn> columns = new ArrayList<>();
        for (ColumnMeta cm : raw.columns()) {
            String key = cm.name();
            String label = colLabels.getOrDefault(key.toLowerCase(Locale.ROOT), key);
            String dt = cm.dataType() == ColumnKind.NUMBER ? "NUMBER" : "STRING";
            columns.add(new ResultColumn(key, label, dt));
        }

        List<Map<String, Object>> rows = new ArrayList<>(raw.rows().size());
        for (QueryRow row : raw.rows()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int i = 0; i < columns.size() && i < row.values().size(); i++) {
                ResultColumn col = columns.get(i);
                String strVal = row.values().get(i);
                if (strVal == null) {
                    map.put(col.name(), null);
                } else if ("NUMBER".equals(col.dataType())) {
                    map.put(col.name(), parseNumberOrString(strVal));
                } else {
                    map.put(col.name(), strVal);
                }
            }
            rows.add(map);
        }

        return new QueryResultData(columns, rows, raw.rowCount(), raw.truncated(), raw.previewLimit());
    }

    private static UsedEvidence toUsedEvidence(AstEvidence ast, List<RetrievedTableEvidence> retrievedTables) {
        List<String> joinPaths = new ArrayList<>();
        for (JoinRelation jr : ast.joinRelations()) {
            joinPaths.add(jr.leftTable() + "." + jr.leftColumn() + " = " + jr.rightTable() + "." + jr.rightColumn());
        }
        Set<String> usedTableSet = new LinkedHashSet<>(ast.usedTables());
        List<String> unusedRetrieved = new ArrayList<>();
        for (RetrievedTableEvidence rt : retrievedTables) {
            if (!usedTableSet.contains(rt.tableName().toLowerCase(Locale.ROOT))) {
                unusedRetrieved.add(rt.tableName());
            }
        }
        return new UsedEvidence(
                ast.usedTables(),
                ast.usedColumns(),
                ast.filterColumns(),
                ast.groupByColumns(),
                ast.orderByColumns(),
                joinPaths,
                unusedRetrieved
        );
    }

    private static Object parseNumberOrString(String raw) {
        try {
            if (raw.contains(".") || raw.contains("e") || raw.contains("E")) {
                return Double.parseDouble(raw);
            }
            return Long.parseLong(raw);
        } catch (NumberFormatException ignored) {
            return raw;
        }
    }

    private static String normalizeSqlKey(String sql) {
        return sql == null ? "" : sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
