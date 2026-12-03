package com.gdufe.nl2sql.module.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.common.DbDialectHelper;
import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine.ChartRecommendation;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedEvidence;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.AttemptTrace;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryDiagnostics;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryExecutionResponse;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryHistorySummary;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryResultData;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.StoredResultMeta;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.UsedEvidence;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dual-dialect (PostgreSQL 16 JSONB + H2 PostgreSQL-compat) audit persistence
 * for query_record and query_attempt_log.
 */
@Repository
public class QueryRepository {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final DbDialectHelper dialect;

    public QueryRepository(JdbcClient jdbc, ObjectMapper objectMapper, DbDialectHelper dialect) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.dialect = dialect;
    }

    public PersistedIds saveExecution(
            Long userId,
            Long databaseId,
            String question,
            String finalStatus,
            String initialSql,
            String finalSql,
            String statusMessage,
            RetrievedEvidence retrievedEvidence,
            UsedEvidence usedEvidence,
            StoredResultMeta resultMeta,
            QueryResultData resultPreview,
            int attemptCount,
            boolean repaired,
            String configFingerprint,
            QueryDiagnostics diagnostics
    ) {
        String requestId = "qry-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        String insertSql = """
                INSERT INTO query_record (
                    request_id, user_id, database_id, question, final_status,
                    initial_sql, final_sql, status_message,
                    retrieved_evidence_json, used_evidence_json, result_meta_json, result_preview_json,
                    attempt_count, repaired, config_fingerprint, model_name,
                    prompt_tokens, completion_tokens, total_latency_ms, sql_exec_ms, created_at
                ) VALUES (
                    :reqId, :userId, :dbId, :question, :status,
                    :initSql, :finalSql, :statusMsg,
                    %s, %s, %s, %s,
                    :attemptCnt, :repaired, :cfgFp, :modelName,
                    :pTok, :cTok, :totalMs, :execMs, NOW()
                )
                """.formatted(
                dialect.jsonParam("retJson"),
                dialect.jsonParam("usedJson"),
                dialect.jsonParam("metaJson"),
                dialect.jsonParam("previewJson")
        );

        jdbc.sql(insertSql)
                .param("reqId", requestId)
                .param("userId", userId)
                .param("dbId", databaseId)
                .param("question", question)
                .param("status", finalStatus)
                .param("initSql", initialSql)
                .param("finalSql", finalSql)
                .param("statusMsg", statusMessage)
                .param("retJson", toJson(retrievedEvidence))
                .param("usedJson", toJson(usedEvidence))
                .param("metaJson", toJson(resultMeta))
                .param("previewJson", toJson(resultPreview))
                .param("attemptCnt", attemptCount)
                .param("repaired", repaired ? 1 : 0)
                .param("cfgFp", configFingerprint)
                .param("modelName", diagnostics.modelName())
                .param("pTok", diagnostics.promptTokens())
                .param("cTok", diagnostics.completionTokens())
                .param("totalMs", diagnostics.totalLatencyMs())
                .param("execMs", diagnostics.sqlExecMs())
                .update();

        PersistedIds ids = jdbc.sql("SELECT id, created_at FROM query_record WHERE request_id = :reqId")
                .param("reqId", requestId)
                .query((rs, n) -> new PersistedIds(rs.getLong("id"), formatTs(rs.getTimestamp("created_at"))))
                .single();

        for (AttemptTrace attempt : diagnostics.attempts()) {
            jdbc.sql("""
                            INSERT INTO query_attempt_log (
                                query_id, attempt_no, candidate_sql, validation_passed, exec_passed,
                                error_category, diagnostic_msg, prompt_tokens, completion_tokens, latency_ms, created_at
                            ) VALUES (
                                :qid, :ano, :sql, :vPass, :ePass,
                                :errCat, :diag, :pTok, :cTok, :lat, NOW()
                            )
                            """)
                    .param("qid", ids.queryId())
                    .param("ano", attempt.attemptNo())
                    .param("sql", attempt.candidateSql())
                    .param("vPass", attempt.validationPassed() ? 1 : 0)
                    .param("ePass", attempt.execPassed() ? 1 : 0)
                    .param("errCat", attempt.errorCategory())
                    .param("diag", attempt.diagnosticMsg())
                    .param("pTok", 0)
                    .param("cTok", 0)
                    .param("lat", attempt.latencyMs())
                    .update();
        }
        return ids;
    }

    public List<QueryHistorySummary> listHistory(Long databaseId, String status) {
        StringBuilder sql = new StringBuilder("""
                SELECT q.id, q.created_at, q.database_id, d.db_name, q.question,
                       q.final_status, q.attempt_count, q.repaired,
                       q.total_latency_ms, (q.prompt_tokens + q.completion_tokens) AS total_tokens
                FROM query_record q
                JOIN ds_database d ON q.database_id = d.id
                WHERE 1=1
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        if (databaseId != null) {
            sql.append(" AND q.database_id = :dbId");
            params.put("dbId", databaseId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND q.final_status = :status");
            params.put("status", status.trim());
        }
        sql.append(" ORDER BY q.id DESC LIMIT 100");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query((rs, n) -> {
            String finalStatus = rs.getString("final_status");
            boolean repaired = rs.getInt("repaired") == 1;
            return new QueryHistorySummary(
                    rs.getLong("id"),
                    formatTs(rs.getTimestamp("created_at")),
                    rs.getLong("database_id"),
                    rs.getString("db_name"),
                    rs.getString("question"),
                    finalStatus,
                    rs.getInt("attempt_count"),
                    repaired,
                    rs.getInt("total_latency_ms"),
                    rs.getInt("total_tokens"),
                    inferScenarioKey(finalStatus, repaired)
            );
        }).list();
    }

    public QueryExecutionResponse findDetailById(Long queryId) {
        RawQueryRow row = jdbc.sql("""
                        SELECT q.id, q.database_id, d.db_name, q.question, q.final_status,
                               q.final_sql, q.status_message, q.retrieved_evidence_json,
                               q.used_evidence_json, q.result_meta_json, q.result_preview_json,
                               q.attempt_count, q.repaired, q.model_name,
                               q.prompt_tokens, q.completion_tokens, q.total_latency_ms, q.sql_exec_ms,
                               q.created_at
                        FROM query_record q
                        JOIN ds_database d ON q.database_id = d.id
                        WHERE q.id = :id
                        """)
                .param("id", queryId)
                .query((rs, n) -> new RawQueryRow(
                        rs.getLong("id"),
                        rs.getLong("database_id"),
                        rs.getString("db_name"),
                        rs.getString("question"),
                        rs.getString("final_status"),
                        rs.getString("final_sql"),
                        rs.getString("status_message"),
                        rs.getString("retrieved_evidence_json"),
                        rs.getString("used_evidence_json"),
                        rs.getString("result_meta_json"),
                        rs.getString("result_preview_json"),
                        rs.getInt("attempt_count"),
                        rs.getInt("repaired") == 1,
                        rs.getString("model_name"),
                        rs.getInt("prompt_tokens"),
                        rs.getInt("completion_tokens"),
                        rs.getInt("total_latency_ms"),
                        rs.getInt("sql_exec_ms"),
                        formatTs(rs.getTimestamp("created_at"))
                ))
                .optional()
                .orElseThrow(() -> ApiException.notFound("查询记录不存在: " + queryId));

        List<AttemptTrace> attempts = jdbc.sql("""
                        SELECT attempt_no, candidate_sql, validation_passed, exec_passed,
                               error_category, diagnostic_msg, latency_ms
                        FROM query_attempt_log
                        WHERE query_id = :qid
                        ORDER BY attempt_no ASC
                        """)
                .param("qid", queryId)
                .query((rs, n) -> new AttemptTrace(
                        rs.getInt("attempt_no"),
                        rs.getString("candidate_sql"),
                        rs.getInt("validation_passed") == 1,
                        rs.getInt("exec_passed") == 1,
                        rs.getString("error_category"),
                        rs.getString("diagnostic_msg"),
                        rs.getInt("latency_ms")
                ))
                .list();

        RetrievedEvidence retrieved = fromJson(row.retrievedJson(), RetrievedEvidence.class);
        UsedEvidence used = fromJson(row.usedJson(), UsedEvidence.class);
        StoredResultMeta meta = fromJson(row.metaJson(), StoredResultMeta.class);
        QueryResultData preview = fromJson(row.previewJson(), QueryResultData.class);

        String badgeText = meta != null && meta.badgeText() != null ? meta.badgeText() : row.finalStatus();
        ChartRecommendation chart = meta != null && meta.chartRecommendation() != null
                ? meta.chartRecommendation()
                : ChartRecommendation.unsupported(null);

        return new QueryExecutionResponse(
                row.id(),
                row.databaseId(),
                row.dbName(),
                row.question(),
                row.finalStatus(),
                badgeText,
                row.statusMessage(),
                row.finalSql(),
                row.repaired(),
                row.attemptCount(),
                meta == null ? List.of() : meta.pipelineSteps(),
                preview,
                chart,
                retrieved,
                used,
                meta == null ? null : meta.clarifySuggestions(),
                meta == null ? null : meta.securityDefenses(),
                new QueryDiagnostics(
                        row.modelName(),
                        row.promptTokens(),
                        row.completionTokens(),
                        row.totalLatencyMs(),
                        row.sqlExecMs(),
                        attempts
                ),
                row.createdAt()
        );
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private <T> T fromJson(String raw, Class<T> clazz) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            String trimmed = raw.trim();
            // H2 JSON column may wrap string parameters in JSON quotes; unwrap cleanly if needed.
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                trimmed = objectMapper.readValue(trimmed, String.class);
            }
            return objectMapper.readValue(trimmed, clazz);
        } catch (Exception e) {
            return null;
        }
    }

    private static String inferScenarioKey(String status, boolean repaired) {
        if ("REJECTED".equals(status)) {
            return "reject";
        }
        if ("NEED_CLARIFICATION".equals(status)) {
            return "clarify";
        }
        if ("SUCCESS".equals(status) && repaired) {
            return "repaired_line";
        }
        return "success_bar";
    }

    private static String formatTs(Timestamp ts) {
        return ts == null ? "-" : ts.toLocalDateTime().format(TS_FMT);
    }

    public record PersistedIds(Long queryId, String createdAt) {}

    private record RawQueryRow(
            Long id,
            Long databaseId,
            String dbName,
            String question,
            String finalStatus,
            String finalSql,
            String statusMessage,
            String retrievedJson,
            String usedJson,
            String metaJson,
            String previewJson,
            int attemptCount,
            boolean repaired,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalLatencyMs,
            int sqlExecMs,
            String createdAt
    ) {}
}
