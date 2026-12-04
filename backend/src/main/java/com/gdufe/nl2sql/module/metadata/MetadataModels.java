package com.gdufe.nl2sql.module.metadata;

import jakarta.validation.constraints.NotBlank;

import java.util.List;
import java.util.Map;

public final class MetadataModels {

    private MetadataModels() {}

    public record DatabaseInfo(
            Long id,
            String dbCode,
            String dbName,
            String dbType,
            String description,
            String activeSnapshot,
            int tableCount,
            String rowCountHint,
            String lastSyncedAt
    ) {}

    public record DatabaseInternal(
            Long id,
            String dbCode,
            String dbName,
            String dbType,
            String connectionRef,
            String description,
            String lastSyncedAt
    ) {}

    public record MetaColumn(
            Long id,
            Long tableId,
            String columnName,
            String dataType,
            boolean isNullable,
            boolean isPrimaryKey,
            String foreignKeyRef,
            String displayName,
            String businessDesc,
            Map<String, String> enumDict,
            List<String> sampleValues,
            boolean isVisible
    ) {}

    public record MetaTable(
            Long id,
            Long databaseId,
            String tableName,
            String displayName,
            String businessDesc,
            String primaryKeyCols,
            long rowCountApprox,
            boolean isVisible,
            List<MetaColumn> columns
    ) {}

    public record MetaRelation(
            Long id,
            Long databaseId,
            String fromTable,
            String fromColumn,
            String toTable,
            String toColumn,
            String cardinality,
            String sourceType,
            String description
    ) {}

    public record DatabaseSchemaTree(
            DatabaseInfo database,
            List<MetaTable> tables,
            List<MetaRelation> relations
    ) {}

    public record BusinessRule(
            Long id,
            Long databaseId,
            String ruleName,
            String keywords,
            String ruleContent,
            String relatedTables,
            int status,
            String updatedAt
    ) {}

    public record UpdateTableRequest(String displayName, String businessDesc, Boolean isVisible) {}

    public record UpdateColumnRequest(
            String displayName,
            String businessDesc,
            Map<String, String> enumDict,
            Boolean isVisible
    ) {}

    public record SaveRuleRequest(
            @NotBlank(message = "规则名称不能为空") String ruleName,
            String keywords,
            @NotBlank(message = "SQL 口径说明不能为空") String ruleContent,
            String relatedTables,
            Integer status
    ) {}

    public record RegisterSqliteRequest(
            @NotBlank(message = "数据库编码不能为空") String dbCode,
            String dbName,
            @NotBlank(message = "SQLite 文件路径不能为空") String sqlitePath,
            String description,
            Boolean rebuildIndex
    ) {}
}
