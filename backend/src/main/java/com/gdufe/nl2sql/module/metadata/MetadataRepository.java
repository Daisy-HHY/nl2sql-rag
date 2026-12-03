package com.gdufe.nl2sql.module.metadata;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.common.DbDialectHelper;
import com.gdufe.nl2sql.module.metadata.MetadataModels.BusinessRule;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInfo;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInternal;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseSchemaTree;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaColumn;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaRelation;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaTable;
import com.gdufe.nl2sql.module.metadata.MetadataModels.SaveRuleRequest;
import com.gdufe.nl2sql.module.metadata.MetadataModels.UpdateColumnRequest;
import com.gdufe.nl2sql.module.metadata.MetadataModels.UpdateTableRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class MetadataRepository {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final DbDialectHelper dialect;

    public MetadataRepository(JdbcClient jdbc, ObjectMapper mapper, DbDialectHelper dialect) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.dialect = dialect;
    }

    public List<DatabaseInfo> listDatabases() {
        List<DatabaseInternal> rows = jdbc.sql("""
                        SELECT id, db_code, db_name, db_type, connection_ref, description, last_synced_at
                        FROM ds_database
                        WHERE status = 1
                        ORDER BY id ASC
                        """)
                .query((rs, n) -> new DatabaseInternal(
                        rs.getLong("id"),
                        rs.getString("db_code"),
                        rs.getString("db_name"),
                        rs.getString("db_type"),
                        rs.getString("connection_ref"),
                        rs.getString("description"),
                        formatTs(rs.getTimestamp("last_synced_at"))
                ))
                .list();

        List<DatabaseInfo> out = new ArrayList<>();
        for (DatabaseInternal db : rows) {
            out.add(toDatabaseInfo(db));
        }
        return out;
    }

    public DatabaseInternal requireInternal(Long databaseId) {
        return jdbc.sql("""
                        SELECT id, db_code, db_name, db_type, connection_ref, description, last_synced_at
                        FROM ds_database
                        WHERE id = :id AND status = 1
                        """)
                .param("id", databaseId)
                .query((rs, n) -> new DatabaseInternal(
                        rs.getLong("id"),
                        rs.getString("db_code"),
                        rs.getString("db_name"),
                        rs.getString("db_type"),
                        rs.getString("connection_ref"),
                        rs.getString("description"),
                        formatTs(rs.getTimestamp("last_synced_at"))
                ))
                .optional()
                .orElseThrow(() -> ApiException.notFound("数据源不存在: " + databaseId));
    }

    public DatabaseInternal requireInternalByCode(String dbCode) {
        return jdbc.sql("""
                        SELECT id, db_code, db_name, db_type, connection_ref, description, last_synced_at
                        FROM ds_database
                        WHERE db_code = :code AND status = 1
                        """)
                .param("code", dbCode)
                .query((rs, n) -> new DatabaseInternal(
                        rs.getLong("id"),
                        rs.getString("db_code"),
                        rs.getString("db_name"),
                        rs.getString("db_type"),
                        rs.getString("connection_ref"),
                        rs.getString("description"),
                        formatTs(rs.getTimestamp("last_synced_at"))
                ))
                .optional()
                .orElseThrow(() -> ApiException.notFound("数据源编码不存在: " + dbCode));
    }

    public DatabaseSchemaTree getSchemaTree(Long databaseId) {
        DatabaseInternal db = requireInternal(databaseId);
        List<MetaRelation> relations = listRelations(databaseId);
        Map<String, String> fkLookup = new LinkedHashMap<>();
        for (MetaRelation rel : relations) {
            fkLookup.put(rel.fromTable() + "." + rel.fromColumn(), rel.toTable() + "." + rel.toColumn());
        }

        List<RawTable> rawTables = jdbc.sql("""
                        SELECT id, database_id, table_name, display_name, business_desc,
                               primary_key_cols, row_count_approx, is_visible
                        FROM meta_table
                        WHERE database_id = :dbId
                        ORDER BY id ASC
                        """)
                .param("dbId", databaseId)
                .query((rs, n) -> new RawTable(
                        rs.getLong("id"),
                        rs.getLong("database_id"),
                        rs.getString("table_name"),
                        rs.getString("display_name"),
                        rs.getString("business_desc"),
                        rs.getString("primary_key_cols"),
                        rs.getLong("row_count_approx"),
                        rs.getInt("is_visible") == 1
                ))
                .list();

        List<MetaTable> tables = new ArrayList<>();
        for (RawTable rt : rawTables) {
            List<MetaColumn> cols = jdbc.sql("""
                            SELECT id, table_id, column_name, data_type, is_nullable, is_primary_key,
                                   display_name, business_desc, enum_dict_json, sample_values_json, is_visible
                            FROM meta_column
                            WHERE table_id = :tableId
                            ORDER BY id ASC
                            """)
                    .param("tableId", rt.id())
                    .query((rs, n) -> {
                        String colName = rs.getString("column_name");
                        return new MetaColumn(
                                rs.getLong("id"),
                                rs.getLong("table_id"),
                                colName,
                                rs.getString("data_type"),
                                rs.getInt("is_nullable") == 1,
                                rs.getInt("is_primary_key") == 1,
                                fkLookup.get(rt.tableName() + "." + colName),
                                nonNull(rs.getString("display_name"), colName),
                                nonNull(rs.getString("business_desc"), ""),
                                parseMap(rs.getString("enum_dict_json")),
                                parseList(rs.getString("sample_values_json")),
                                rs.getInt("is_visible") == 1
                        );
                    })
                    .list();

            tables.add(new MetaTable(
                    rt.id(),
                    rt.databaseId(),
                    rt.tableName(),
                    nonNull(rt.displayName(), rt.tableName()),
                    nonNull(rt.businessDesc(), ""),
                    nonNull(rt.primaryKeyCols(), ""),
                    rt.rowCountApprox(),
                    rt.isVisible(),
                    cols
            ));
        }

        return new DatabaseSchemaTree(toDatabaseInfo(db), tables, relations);
    }

    public List<MetaRelation> listRelations(Long databaseId) {
        return jdbc.sql("""
                        SELECT id, database_id, from_table, from_column, to_table, to_column,
                               cardinality, source_type, description
                        FROM meta_relation
                        WHERE database_id = :dbId
                        ORDER BY id ASC
                        """)
                .param("dbId", databaseId)
                .query((rs, n) -> new MetaRelation(
                        rs.getLong("id"),
                        rs.getLong("database_id"),
                        rs.getString("from_table"),
                        rs.getString("from_column"),
                        rs.getString("to_table"),
                        rs.getString("to_column"),
                        rs.getString("cardinality"),
                        rs.getString("source_type"),
                        nonNull(rs.getString("description"), "")
                ))
                .list();
    }

    public void updateTable(Long tableId, UpdateTableRequest req) {
        int updated = jdbc.sql("""
                        UPDATE meta_table
                        SET display_name = COALESCE(:displayName, display_name),
                            business_desc = COALESCE(:businessDesc, business_desc),
                            is_visible = COALESCE(:isVisible, is_visible),
                            updated_at = NOW()
                        WHERE id = :id
                        """)
                .param("displayName", req.displayName())
                .param("businessDesc", req.businessDesc())
                .param("isVisible", req.isVisible() == null ? null : (req.isVisible() ? 1 : 0))
                .param("id", tableId)
                .update();
        if (updated == 0) {
            throw ApiException.notFound("表元数据不存在: " + tableId);
        }
    }

    public void updateColumn(Long columnId, UpdateColumnRequest req) {
        String enumJson = req.enumDict() == null ? null : toJson(req.enumDict());
        String sql = """
                UPDATE meta_column
                SET display_name = COALESCE(:displayName, display_name),
                    business_desc = COALESCE(:businessDesc, business_desc),
                    enum_dict_json = COALESCE(%s, enum_dict_json),
                    is_visible = COALESCE(:isVisible, is_visible),
                    updated_at = NOW()
                WHERE id = :id
                """.formatted(dialect.jsonParam("enumJson"));
        int updated = jdbc.sql(sql)
                .param("displayName", req.displayName())
                .param("businessDesc", req.businessDesc())
                .param("enumJson", enumJson)
                .param("isVisible", req.isVisible() == null ? null : (req.isVisible() ? 1 : 0))
                .param("id", columnId)
                .update();
        if (updated == 0) {
            throw ApiException.notFound("字段元数据不存在: " + columnId);
        }
    }

    public List<BusinessRule> listBusinessRules(Long databaseId) {
        return jdbc.sql("""
                        SELECT id, database_id, rule_name, keywords, rule_content, related_tables, status, updated_at
                        FROM kb_business_rule
                        WHERE database_id = :dbId
                        ORDER BY id DESC
                        """)
                .param("dbId", databaseId)
                .query((rs, n) -> new BusinessRule(
                        rs.getLong("id"),
                        rs.getLong("database_id"),
                        rs.getString("rule_name"),
                        nonNull(rs.getString("keywords"), ""),
                        rs.getString("rule_content"),
                        nonNull(rs.getString("related_tables"), ""),
                        rs.getInt("status"),
                        formatTs(rs.getTimestamp("updated_at"))
                ))
                .list();
    }

    public BusinessRule createRule(Long databaseId, SaveRuleRequest req) {
        requireInternal(databaseId);
        jdbc.sql("""
                        INSERT INTO kb_business_rule (database_id, rule_name, keywords, rule_content, related_tables, status, updated_at)
                        VALUES (:dbId, :name, :keywords, :content, :tables, :status, NOW())
                        """)
                .param("dbId", databaseId)
                .param("name", req.ruleName().trim())
                .param("keywords", nonNull(req.keywords(), ""))
                .param("content", req.ruleContent().trim())
                .param("tables", nonNull(req.relatedTables(), ""))
                .param("status", req.status() == null ? 1 : req.status())
                .update();
        return listBusinessRules(databaseId).get(0);
    }

    public void deleteRule(Long ruleId) {
        int removed = jdbc.sql("DELETE FROM kb_business_rule WHERE id = :id")
                .param("id", ruleId)
                .update();
        if (removed == 0) {
            throw ApiException.notFound("业务规则不存在: " + ruleId);
        }
    }

    private DatabaseInfo toDatabaseInfo(DatabaseInternal db) {
        Integer tblCount = jdbc.sql("SELECT COUNT(*) FROM meta_table WHERE database_id = :dbId")
                .param("dbId", db.id())
                .query(Integer.class)
                .single();
        Long approxSum = jdbc.sql("SELECT COALESCE(SUM(row_count_approx), 0) FROM meta_table WHERE database_id = :dbId")
                .param("dbId", db.id())
                .query(Long.class)
                .single();
        String snap = jdbc.sql("""
                        SELECT version_tag FROM kb_index_snapshot
                        WHERE database_id = :dbId AND index_type = 'SCHEMA' AND is_active = 1
                        ORDER BY id DESC LIMIT 1
                        """)
                .param("dbId", db.id())
                .query(String.class)
                .optional()
                .orElse("未构建索引");
        String hint = tblCount + " 张表 · 约 " + approxSum + " 条记录";
        return new DatabaseInfo(
                db.id(),
                db.dbCode(),
                db.dbName(),
                db.dbType(),
                nonNull(db.description(), ""),
                snap,
                tblCount,
                hint,
                db.lastSyncedAt()
        );
    }

    private Map<String, String> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            String normalized = unwrapH2JsonString(json);
            return mapper.readValue(normalized, new TypeReference<Map<String, String>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> parseList(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            String normalized = unwrapH2JsonString(json);
            return mapper.readValue(normalized, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private String unwrapH2JsonString(String raw) throws Exception {
        String trimmed = raw.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return mapper.readValue(trimmed, String.class);
        }
        return trimmed;
    }

    private String toJson(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String formatTs(Timestamp ts) {
        return ts == null ? "-" : ts.toLocalDateTime().format(FMT);
    }

    private static String nonNull(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val;
    }

    private record RawTable(
            Long id,
            Long databaseId,
            String tableName,
            String displayName,
            String businessDesc,
            String primaryKeyCols,
            long rowCountApprox,
            boolean isVisible
    ) {}
}
