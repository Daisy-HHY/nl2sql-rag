package com.gdufe.nl2sql.module.executor;

import com.gdufe.nl2sql.module.executor.ExecutorModels.ColumnKind;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ColumnMeta;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ExecutionOutcome;
import com.gdufe.nl2sql.module.executor.ExecutorModels.QueryResult;
import com.gdufe.nl2sql.module.executor.ExecutorModels.QueryRow;
import com.gdufe.nl2sql.module.executor.ExecutorModels.SqliteTarget;
import com.gdufe.nl2sql.module.validator.GuardModels.ErrorCategory;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardDiagnostic;
import com.gdufe.nl2sql.module.validator.GuardModels.ValidatedSql;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Strictly read-only SQLite executor.
 * Compile-time invariant: accepts ONLY ValidatedSql (unforgeable sealed token).
 */
@Component
public final class ReadOnlySqliteExecutor {

    public ExecutionOutcome execute(ValidatedSql validatedSql, SqliteTarget target, Duration timeout) {
        Objects.requireNonNull(validatedSql, "validatedSql");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(timeout, "timeout");

        long startNanos = System.nanoTime();
        if (!Files.isRegularFile(target.dbPath())) {
            return new ExecutionOutcome.Failed(
                    GuardDiagnostic.of(
                            ErrorCategory.DB_OPEN_FAILED,
                            target.dbPath().toString(),
                            "Target SQLite database file does not exist: " + target.dbPath(),
                            "Ensure demo SQLite file is seeded before execution."
                    ),
                    elapsedMs(startNanos)
            );
        }

        int timeoutSeconds = Math.max(1, (int) timeout.toSeconds());
        int previewLimit = validatedSql.previewLimit();

        try (Connection conn = DriverManager.getConnection(target.readOnlyJdbcUri());
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(timeoutSeconds);

            try (ResultSet rs = stmt.executeQuery(validatedSql.executionSql())) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<ColumnMeta> columns = new ArrayList<>(colCount);
                for (int i = 1; i <= colCount; i++) {
                    String label = meta.getColumnLabel(i);
                    int sqlType = meta.getColumnType(i);
                    columns.add(new ColumnMeta(label, mapKind(sqlType)));
                }

                List<QueryRow> rows = new ArrayList<>();
                boolean truncated = false;
                while (rs.next()) {
                    if (rows.size() >= previewLimit) {
                        truncated = true;
                        break;
                    }
                    List<String> values = new ArrayList<>(colCount);
                    for (int i = 1; i <= colCount; i++) {
                        Object val = rs.getObject(i);
                        values.add(val == null ? null : String.valueOf(val));
                    }
                    rows.add(new QueryRow(values));
                }

                return new ExecutionOutcome.Succeeded(new QueryResult(
                        columns,
                        rows,
                        rows.size(),
                        truncated,
                        previewLimit,
                        elapsedMs(startNanos)
                ));
            }
        } catch (SQLException e) {
            String msg = e.getMessage() == null ? "SQLite execution error" : e.getMessage();
            ErrorCategory category = msg.toLowerCase(Locale.ROOT).contains("timeout")
                    || msg.toLowerCase(Locale.ROOT).contains("interrupt")
                    ? ErrorCategory.EXECUTION_TIMEOUT
                    : ErrorCategory.SQL_RUNTIME_ERROR;
            return new ExecutionOutcome.Failed(
                    GuardDiagnostic.of(category, "", msg, "Inspect SQL syntax, column types, or query cost."),
                    elapsedMs(startNanos)
            );
        }
    }

    private static ColumnKind mapKind(int sqlType) {
        return switch (sqlType) {
            case Types.INTEGER, Types.BIGINT, Types.SMALLINT, Types.TINYINT,
                 Types.FLOAT, Types.DOUBLE, Types.REAL, Types.NUMERIC, Types.DECIMAL -> ColumnKind.NUMBER;
            case Types.NULL -> ColumnKind.NULL;
            default -> ColumnKind.STRING;
        };
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
