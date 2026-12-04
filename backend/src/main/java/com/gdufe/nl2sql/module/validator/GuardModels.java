package com.gdufe.nl2sql.module.validator;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Strongly-typed domain models for the 4-layer JSqlParser static guard.
 * Promoted from prototype/nl2sql-guard-slice per ADR-005 & ADR-006 (Java 21 + PostgreSQL 16).
 */
public final class GuardModels {

    private GuardModels() {}

    public enum SqlDialect {
        SQLITE,
        POSTGRESQL,
        MYSQL
    }

    public enum ErrorCategory {
        FORBIDDEN_OP(false),
        MULTI_STATEMENT(false),
        SYNTAX_ERROR(true),
        UNKNOWN_TABLE(true),
        UNKNOWN_COLUMN(true),
        AMBIGUOUS_COLUMN(true),
        CARTESIAN_PRODUCT(true),
        EXECUTION_TIMEOUT(true),
        SQL_RUNTIME_ERROR(true),
        DB_OPEN_FAILED(false);

        private final boolean repairable;

        ErrorCategory(boolean repairable) {
            this.repairable = repairable;
        }

        public boolean isRepairable() {
            return repairable;
        }
    }

    public record GuardDiagnostic(
            ErrorCategory category,
            boolean repairable,
            String offendingToken,
            String message,
            String repairHint
    ) {
        public static GuardDiagnostic of(
                ErrorCategory category,
                String offendingToken,
                String message,
                String repairHint
        ) {
            return new GuardDiagnostic(
                    Objects.requireNonNull(category, "category"),
                    category.isRepairable(),
                    offendingToken == null ? "" : offendingToken,
                    Objects.requireNonNull(message, "message"),
                    repairHint == null ? "" : repairHint
            );
        }
    }

    public record TableSchema(String tableName, Set<String> columns) {
        public TableSchema {
            Objects.requireNonNull(tableName, "tableName");
            Objects.requireNonNull(columns, "columns");
            TreeSet<String> normalized = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String col : columns) {
                normalized.add(col.toLowerCase(Locale.ROOT));
            }
            tableName = tableName.toLowerCase(Locale.ROOT);
            columns = Set.copyOf(normalized);
        }

        public boolean hasColumn(String columnName) {
            return columnName != null && columns.contains(columnName.toLowerCase(Locale.ROOT));
        }
    }

    public record SchemaCatalog(String dbCode, SqlDialect dialect, Map<String, TableSchema> tables) {
        public SchemaCatalog {
            Objects.requireNonNull(dbCode, "dbCode");
            Objects.requireNonNull(dialect, "dialect");
            Objects.requireNonNull(tables, "tables");
            Map<String, TableSchema> normalized = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (TableSchema table : tables.values()) {
                normalized.put(table.tableName(), table);
            }
            tables = Map.copyOf(normalized);
        }

        public TableSchema findTable(String tableName) {
            if (tableName == null) {
                return null;
            }
            return tables.get(tableName.toLowerCase(Locale.ROOT));
        }

        public Set<String> tableNames() {
            return tables.keySet();
        }
    }

    public record GuardPolicy(int previewLimit, Duration queryTimeout, boolean blockCartesian) {
        public static final GuardPolicy DEFAULT = new GuardPolicy(200, Duration.ofSeconds(5), true);

        public GuardPolicy {
            if (previewLimit <= 0 || previewLimit > 1000) {
                throw new IllegalArgumentException("previewLimit must be within 1..1000");
            }
            Objects.requireNonNull(queryTimeout, "queryTimeout");
            if (queryTimeout.isZero() || queryTimeout.isNegative()) {
                throw new IllegalArgumentException("queryTimeout must be positive");
            }
        }
    }

    public record JoinRelation(String leftTable, String leftColumn, String rightTable, String rightColumn) {}

    public record AstEvidence(
            List<String> usedTables,
            List<String> usedColumns,
            List<String> filterColumns,
            List<String> groupByColumns,
            List<String> orderByColumns,
            List<JoinRelation> joinRelations
    ) {
        public AstEvidence {
            usedTables = List.copyOf(usedTables);
            usedColumns = List.copyOf(usedColumns);
            filterColumns = List.copyOf(filterColumns);
            groupByColumns = List.copyOf(groupByColumns);
            orderByColumns = List.copyOf(orderByColumns);
            joinRelations = List.copyOf(joinRelations);
        }
    }

    /**
     * Unforgeable validated SQL capability: only package-private ValidatedSqlImpl
     * inside module.validator can construct it.
     */
    public sealed interface ValidatedSql permits ValidatedSqlImpl {
        String originalSql();

        String normalizedSql();

        String executionSql();

        boolean limitApplied();

        int previewLimit();

        AstEvidence evidence();
    }

    record ValidatedSqlImpl(
            String originalSql,
            String normalizedSql,
            String executionSql,
            boolean limitApplied,
            int previewLimit,
            AstEvidence evidence
    ) implements ValidatedSql {}

    public sealed interface GuardOutcome permits GuardOutcome.Approved, GuardOutcome.Rejected {

        record Approved(ValidatedSql validatedSql) implements GuardOutcome {}

        record Rejected(List<GuardDiagnostic> diagnostics, boolean repairable, String rawSql)
                implements GuardOutcome {
            public Rejected {
                diagnostics = List.copyOf(diagnostics);
            }

            public String toPromptFeedback() {
                StringBuilder sb = new StringBuilder();
                for (GuardDiagnostic d : diagnostics) {
                    sb.append('[').append(d.category().name()).append("] ")
                            .append(d.message());
                    if (!d.repairHint().isBlank()) {
                        sb.append(" Hint: ").append(d.repairHint());
                    }
                    sb.append('\n');
                }
                return sb.toString().trim();
            }
        }
    }
}
