package com.gdufe.nl2sql.module.workflow;

import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine.ChartRecommendation;
import com.gdufe.nl2sql.module.executor.ChartRecommendationEngine.ResultColumn;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedEvidence;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;

public final class WorkflowModels {

    private WorkflowModels() {}

    public record WorkflowOptions(
            boolean enableSchemaRetrieval,
            boolean enableExampleRetrieval,
            boolean enableRepair,
            int maxRepairAttempts,
            String excludeQuestionId,
            String schemaRetrievalMode,
            boolean enableFkCompletion,
            String exampleSelectionMode,
            int topKExamples,
            String evidence,
            String exampleDatasetSplit,
            boolean benchmarkMode,
            String chatModelOverride
    ) {
        public WorkflowOptions {
            schemaRetrievalMode = (schemaRetrievalMode == null || schemaRetrievalMode.isBlank()) ? "HYBRID" : schemaRetrievalMode.trim().toUpperCase(java.util.Locale.ROOT);
            exampleSelectionMode = (exampleSelectionMode == null || exampleSelectionMode.isBlank()) ? "SIMILAR" : exampleSelectionMode.trim().toUpperCase(java.util.Locale.ROOT);
            topKExamples = topKExamples <= 0 ? 3 : Math.min(8, topKExamples);
            exampleDatasetSplit = (exampleDatasetSplit == null || exampleDatasetSplit.isBlank()) ? null : exampleDatasetSplit.trim().toUpperCase(java.util.Locale.ROOT);
            chatModelOverride = (chatModelOverride == null || chatModelOverride.isBlank()) ? null : chatModelOverride.trim();
        }

        public WorkflowOptions(
                boolean enableSchemaRetrieval,
                boolean enableExampleRetrieval,
                boolean enableRepair,
                int maxRepairAttempts,
                String excludeQuestionId
        ) {
            this(enableSchemaRetrieval, enableExampleRetrieval, enableRepair, maxRepairAttempts, excludeQuestionId,
                    "HYBRID", true, "SIMILAR", 3, null, null, false, null);
        }

        public static final WorkflowOptions DEFAULT = new WorkflowOptions(true, true, true, 2, null);

        public int clampedMaxRepairs() {
            if (!enableRepair) {
                return 0;
            }
            return Math.max(0, Math.min(2, maxRepairAttempts));
        }

        public String configFingerprint() {
            StringBuilder sb = new StringBuilder();
            sb.append("S").append(enableSchemaRetrieval ? 1 : 0)
                    .append("_E").append(enableExampleRetrieval ? 1 : 0)
                    .append("_R").append(enableRepair ? 1 : 0)
                    .append("_M").append(clampedMaxRepairs());
            if (!"HYBRID".equals(schemaRetrievalMode)) {
                sb.append("_").append(schemaRetrievalMode);
            }
            if (!enableFkCompletion) {
                sb.append("_NOFK");
            }
            if (!"SIMILAR".equals(exampleSelectionMode)) {
                sb.append("_EX").append(exampleSelectionMode);
            }
            if (exampleDatasetSplit != null) {
                sb.append("_").append(exampleDatasetSplit);
            }
            if (chatModelOverride != null) {
                sb.append("_MDL");
            }
            return sb.toString();
        }
    }

    public record QueryRequest(
            @NotNull(message = "请选择目标数据源") Long databaseId,
            @NotBlank(message = "查询问题不能为空") String question,
            Boolean enableSchemaRetrieval,
            Boolean enableExampleRetrieval,
            Boolean enableRepair,
            Integer maxRepairAttempts
    ) {
        public QueryRequest(Long databaseId, String question) {
            this(databaseId, question, null, null, null, null);
        }
    }

    public record EvalSingleRequest(
            Long databaseId,
            String dbCode,
            String databaseCode,
            @NotBlank(message = "评测问题不能为空") String question,
            String evidence,
            Boolean enableSchemaRetrieval,
            Boolean enableExampleRetrieval,
            Boolean enableRepair,
            Integer maxRepairAttempts,
            String excludeQuestionId,
            String schemaRetrievalMode,
            Boolean enableFkCompletion,
            String exampleSelectionMode,
            Integer topKExamples,
            String exampleDatasetSplit,
            Boolean benchmarkMode,
            String chatModelOverride
    ) {
        public String resolvedDbCode() {
            if (dbCode != null && !dbCode.isBlank()) {
                return dbCode.trim();
            }
            if (databaseCode != null && !databaseCode.isBlank()) {
                return databaseCode.trim();
            }
            return null;
        }

        public WorkflowOptions toOptions() {
            return new WorkflowOptions(
                    enableSchemaRetrieval == null || enableSchemaRetrieval,
                    enableExampleRetrieval == null || enableExampleRetrieval,
                    enableRepair == null || enableRepair,
                    maxRepairAttempts == null ? 2 : maxRepairAttempts,
                    excludeQuestionId,
                    schemaRetrievalMode,
                    enableFkCompletion == null || enableFkCompletion,
                    exampleSelectionMode,
                    topKExamples == null ? 3 : topKExamples,
                    evidence,
                    exampleDatasetSplit,
                    benchmarkMode == null || benchmarkMode,
                    chatModelOverride
            );
        }
    }

    public record PipelineStep(String name, String state, String durationMs) {}

    public record QueryResultData(
            List<ResultColumn> columns,
            List<Map<String, Object>> rows,
            int rowCount,
            boolean truncated,
            int previewLimit
    ) {
        public QueryResultData {
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }

    public record UsedEvidence(
            List<String> tables,
            List<String> selectColumns,
            List<String> filterColumns,
            List<String> groupByColumns,
            List<String> orderByColumns,
            List<String> joinPaths,
            List<String> unusedRetrievedTables
    ) {
        public UsedEvidence {
            tables = tables == null ? List.of() : List.copyOf(tables);
            selectColumns = selectColumns == null ? List.of() : List.copyOf(selectColumns);
            filterColumns = filterColumns == null ? List.of() : List.copyOf(filterColumns);
            groupByColumns = groupByColumns == null ? List.of() : List.copyOf(groupByColumns);
            orderByColumns = orderByColumns == null ? List.of() : List.copyOf(orderByColumns);
            joinPaths = joinPaths == null ? List.of() : List.copyOf(joinPaths);
            unusedRetrievedTables = unusedRetrievedTables == null ? List.of() : List.copyOf(unusedRetrievedTables);
        }
    }

    public record AttemptTrace(
            int attemptNo,
            String candidateSql,
            boolean validationPassed,
            boolean execPassed,
            String errorCategory,
            String diagnosticMsg,
            int latencyMs
    ) {}

    public record SecurityDefenseLayer(String layer, String status, String detail) {}

    public record QueryDiagnostics(
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalLatencyMs,
            int sqlExecMs,
            List<AttemptTrace> attempts
    ) {
        public QueryDiagnostics {
            attempts = attempts == null ? List.of() : List.copyOf(attempts);
        }
    }

    public record QueryExecutionResponse(
            Long queryId,
            Long databaseId,
            String databaseName,
            String question,
            String finalStatus,
            String badgeText,
            String statusMessage,
            String finalSql,
            boolean repaired,
            int attemptCount,
            List<PipelineStep> pipelineSteps,
            QueryResultData result,
            ChartRecommendation chartRecommendation,
            RetrievedEvidence retrievedEvidence,
            UsedEvidence usedEvidence,
            List<String> clarifySuggestions,
            List<SecurityDefenseLayer> securityDefenses,
            QueryDiagnostics diagnostics,
            String createdAt
    ) {
        public QueryExecutionResponse {
            pipelineSteps = pipelineSteps == null ? List.of() : List.copyOf(pipelineSteps);
            clarifySuggestions = clarifySuggestions == null ? null : List.copyOf(clarifySuggestions);
            securityDefenses = securityDefenses == null ? null : List.copyOf(securityDefenses);
        }
    }

    public record QueryHistorySummary(
            Long queryId,
            String createdAt,
            Long databaseId,
            String databaseName,
            String question,
            String finalStatus,
            int attemptCount,
            boolean repaired,
            int totalLatencyMs,
            int totalTokens,
            String scenarioKey
    ) {}

    public record LlmGenerationOutput(
            String action,
            String sql,
            String clarification,
            List<String> suggestions,
            String modelName,
            int promptTokens,
            int completionTokens,
            int latencyMs
    ) {
        public LlmGenerationOutput {
            suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
        }
    }

    public record StoredResultMeta(
            String badgeText,
            List<PipelineStep> pipelineSteps,
            ChartRecommendation chartRecommendation,
            List<String> clarifySuggestions,
            List<SecurityDefenseLayer> securityDefenses
    ) {}
}
