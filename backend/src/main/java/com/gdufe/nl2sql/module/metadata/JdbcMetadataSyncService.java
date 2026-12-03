package com.gdufe.nl2sql.module.metadata;

import com.gdufe.nl2sql.module.executor.ExecutorModels.SqliteTarget;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInternal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Introspects target read-only SQLite databases using JDBC DatabaseMetaData
 * and upserts physical schema into PostgreSQL while preserving manual Chinese annotations.
 */
@Service
public class JdbcMetadataSyncService {

    private final JdbcClient jdbc;
    private final MetadataRepository metadataRepository;

    public JdbcMetadataSyncService(JdbcClient jdbc, MetadataRepository metadataRepository) {
        this.jdbc = jdbc;
        this.metadataRepository = metadataRepository;
    }

    public int syncDatabase(Long databaseId) {
        DatabaseInternal db = metadataRepository.requireInternal(databaseId);
        Path sqlitePath = Path.of(db.connectionRef()).toAbsolutePath().normalize();
        String uri = new SqliteTarget(sqlitePath).readOnlyJdbcUri();

        int syncedTables = 0;
        try (Connection conn = DriverManager.getConnection(uri)) {
            DatabaseMetaData meta = conn.getMetaData();
            List<String> tableNames = readUserTables(meta);

            jdbc.sql("DELETE FROM meta_relation WHERE database_id = :dbId AND source_type = 'FOREIGN_KEY'")
                    .param("dbId", databaseId)
                    .update();

            for (String tableName : tableNames) {
                Set<String> pkCols = readPrimaryKeys(meta, tableName);
                long rowCount = countRows(conn, tableName);
                Long tableId = upsertTable(databaseId, tableName, String.join(",", pkCols), rowCount);
                syncColumns(meta, databaseId, tableId, tableName, pkCols);
                syncForeignKeys(meta, databaseId, tableName);
                syncedTables++;
            }

            jdbc.sql("UPDATE ds_database SET last_synced_at = NOW(), updated_at = NOW() WHERE id = :id")
                    .param("id", databaseId)
                    .update();
            return syncedTables;
        } catch (Exception e) {
            throw new IllegalStateException("JDBC 元数据采集失败 (" + db.dbCode() + "): " + e.getMessage(), e);
        }
    }

    private List<String> readUserTables(DatabaseMetaData meta) throws Exception {
        List<String> names = new ArrayList<>();
        try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name != null && !name.toLowerCase(Locale.ROOT).startsWith("sqlite_")) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private Set<String> readPrimaryKeys(DatabaseMetaData meta, String tableName) throws Exception {
        Set<String> pks = new LinkedHashSet<>();
        try (ResultSet rs = meta.getPrimaryKeys(null, null, tableName)) {
            while (rs.next()) {
                String col = rs.getString("COLUMN_NAME");
                if (col != null) {
                    pks.add(col);
                }
            }
        }
        return pks;
    }

    private long countRows(Connection conn, String tableName) {
        String safe = tableName.replace("\"", "\"\"");
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"" + safe + "\"")) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private Long upsertTable(Long databaseId, String tableName, String pkCols, long rowCount) {
        Long existing = jdbc.sql("SELECT id FROM meta_table WHERE database_id = :dbId AND table_name = :t")
                .param("dbId", databaseId)
                .param("t", tableName)
                .query(Long.class)
                .optional()
                .orElse(null);

        if (existing != null) {
            jdbc.sql("""
                            UPDATE meta_table
                            SET primary_key_cols = :pk, row_count_approx = :cnt, updated_at = NOW()
                            WHERE id = :id
                            """)
                    .param("pk", pkCols)
                    .param("cnt", rowCount)
                    .param("id", existing)
                    .update();
            return existing;
        }

        jdbc.sql("""
                        INSERT INTO meta_table (database_id, table_name, primary_key_cols, row_count_approx, is_visible, updated_at)
                        VALUES (:dbId, :t, :pk, :cnt, 1, NOW())
                        """)
                .param("dbId", databaseId)
                .param("t", tableName)
                .param("pk", pkCols)
                .param("cnt", rowCount)
                .update();

        return jdbc.sql("SELECT id FROM meta_table WHERE database_id = :dbId AND table_name = :t")
                .param("dbId", databaseId)
                .param("t", tableName)
                .query(Long.class)
                .single();
    }

    private void syncColumns(
            DatabaseMetaData meta,
            Long databaseId,
            Long tableId,
            String tableName,
            Set<String> pkCols
    ) throws Exception {
        try (ResultSet rs = meta.getColumns(null, null, tableName, "%")) {
            while (rs.next()) {
                String colName = rs.getString("COLUMN_NAME");
                String dataType = rs.getString("TYPE_NAME");
                int nullable = rs.getInt("NULLABLE") == DatabaseMetaData.columnNoNulls ? 0 : 1;
                int isPk = pkCols.contains(colName) ? 1 : 0;

                Long colId = jdbc.sql("SELECT id FROM meta_column WHERE table_id = :tid AND column_name = :c")
                        .param("tid", tableId)
                        .param("c", colName)
                        .query(Long.class)
                        .optional()
                        .orElse(null);

                if (colId != null) {
                    jdbc.sql("""
                                    UPDATE meta_column
                                    SET data_type = :dt, is_nullable = :nul, is_primary_key = :pk, updated_at = NOW()
                                    WHERE id = :id
                                    """)
                            .param("dt", dataType == null ? "TEXT" : dataType)
                            .param("nul", nullable)
                            .param("pk", isPk)
                            .param("id", colId)
                            .update();
                } else {
                    jdbc.sql("""
                                    INSERT INTO meta_column (database_id, table_id, column_name, data_type, is_nullable, is_primary_key, is_visible, updated_at)
                                    VALUES (:dbId, :tid, :c, :dt, :nul, :pk, 1, NOW())
                                    """)
                            .param("dbId", databaseId)
                            .param("tid", tableId)
                            .param("c", colName)
                            .param("dt", dataType == null ? "TEXT" : dataType)
                            .param("nul", nullable)
                            .param("pk", isPk)
                            .update();
                }
            }
        }
    }

    private void syncForeignKeys(DatabaseMetaData meta, Long databaseId, String tableName) throws Exception {
        try (ResultSet rs = meta.getImportedKeys(null, null, tableName)) {
            while (rs.next()) {
                String fkCol = rs.getString("FKCOLUMN_NAME");
                String pkTable = rs.getString("PKTABLE_NAME");
                String pkCol = rs.getString("PKCOLUMN_NAME");
                jdbc.sql("""
                                INSERT INTO meta_relation (database_id, from_table, from_column, to_table, to_column, cardinality, source_type, description)
                                VALUES (:dbId, :ft, :fc, :tt, :tc, 'N:1', 'FOREIGN_KEY', :desc)
                                """)
                        .param("dbId", databaseId)
                        .param("ft", tableName)
                        .param("fc", fkCol)
                        .param("tt", pkTable)
                        .param("tc", pkCol)
                        .param("desc", tableName + "." + fkCol + " 关联 " + pkTable + "." + pkCol)
                        .update();
            }
        }
    }
}
