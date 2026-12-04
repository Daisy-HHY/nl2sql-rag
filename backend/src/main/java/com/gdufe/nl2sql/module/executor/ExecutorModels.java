package com.gdufe.nl2sql.module.executor;

import com.gdufe.nl2sql.module.validator.GuardModels.GuardDiagnostic;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Strongly-typed models for the read-only SQLite executor.
 */
public final class ExecutorModels {

    private ExecutorModels() {}

    public record SqliteTarget(Path dbPath) {
        public SqliteTarget {
            Objects.requireNonNull(dbPath, "dbPath");
        }

        public String readOnlyJdbcUri() {
            String normalized = dbPath.toAbsolutePath().normalize().toString().replace('\\', '/');
            if (!normalized.startsWith("/")) {
                normalized = "/" + normalized;
            }
            return "jdbc:sqlite:file:" + normalized + "?mode=ro&immutable=1";
        }
    }

    public enum ColumnKind {
        STRING,
        NUMBER,
        NULL
    }

    public record ColumnMeta(String name, ColumnKind dataType) {}

    public record QueryRow(List<String> values) {
        public QueryRow {
            Objects.requireNonNull(values, "values");
            // Preserve SQL NULL cells cleanly (List.copyOf throws NPE on null elements)
            values = Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    public record QueryResult(
            List<ColumnMeta> columns,
            List<QueryRow> rows,
            int rowCount,
            boolean truncated,
            int previewLimit,
            long execMs
    ) {
        public QueryResult {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }

    public sealed interface ExecutionOutcome permits ExecutionOutcome.Succeeded, ExecutionOutcome.Failed {
        record Succeeded(QueryResult result) implements ExecutionOutcome {}

        record Failed(GuardDiagnostic error, long execMs) implements ExecutionOutcome {}
    }
}
