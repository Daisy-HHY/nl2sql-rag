package com.gdufe.nl2sql.module.knowledge;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

public final class KnowledgeModels {

    private KnowledgeModels() {}

    public record FewShotExample(
            Long id,
            String datasetSplit,
            String sourceDbCode,
            String question,
            String sqlText,
            String schemaHint,
            String difficulty,
            boolean isApproved,
            String createdAt
    ) {}

    public record IndexSnapshot(
            Long id,
            Long databaseId,
            String databaseName,
            String indexType,
            String versionTag,
            String embeddingModel,
            int docCount,
            boolean isActive,
            String createdAt
    ) {}

    public record RetrievedTableEvidence(
            String tableName,
            String displayName,
            String source,
            double score
    ) {}

    public record RetrievedColumnEvidence(
            String tableName,
            String columnName,
            String displayName,
            double score
    ) {}

    public record RetrievedRuleEvidence(
            Long ruleId,
            String ruleName,
            String content
    ) {}

    public record RetrievedExampleEvidence(
            Long exampleId,
            String sourceDb,
            String split,
            String question,
            double score
    ) {}

    public record RetrievedEvidence(
            String indexVersion,
            List<RetrievedTableEvidence> tables,
            List<RetrievedColumnEvidence> columns,
            List<RetrievedRuleEvidence> rules,
            List<RetrievedExampleEvidence> examples
    ) {
        public RetrievedEvidence {
            tables = tables == null ? List.of() : List.copyOf(tables);
            columns = columns == null ? List.of() : List.copyOf(columns);
            rules = rules == null ? List.of() : List.copyOf(rules);
            examples = examples == null ? List.of() : List.copyOf(examples);
        }
    }

    public record SchemaRetrievalResult(
            String indexVersion,
            List<RetrievedTableEvidence> tables,
            List<RetrievedColumnEvidence> columns,
            List<RetrievedRuleEvidence> rules,
            String schemaPromptContext,
            long latencyMs
    ) {
        public SchemaRetrievalResult {
            tables = tables == null ? List.of() : List.copyOf(tables);
            columns = columns == null ? List.of() : List.copyOf(columns);
            rules = rules == null ? List.of() : List.copyOf(rules);
        }
    }

    public record SaveExampleRequest(
            @NotBlank(message = "数据集划分不能为空") String datasetSplit,
            @NotBlank(message = "来源库编码不能为空") String sourceDbCode,
            @NotBlank(message = "示例问题不能为空") String question,
            @NotBlank(message = "示例 SQL 不能为空") String sqlText,
            String schemaHint,
            String difficulty,
            Boolean isApproved
    ) {}

    public record RebuildIndexRequest(
            Long databaseId,
            Boolean rebuildExamples,
            String indexType
    ) {
        public RebuildIndexRequest(Long databaseId, Boolean rebuildExamples) {
            this(databaseId, rebuildExamples, null);
        }
    }
}
