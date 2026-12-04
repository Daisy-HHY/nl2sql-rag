package com.gdufe.nl2sql.module.eval;

import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.IndexSnapshot;
import com.gdufe.nl2sql.module.knowledge.LuceneHybridRetrievalService;
import com.gdufe.nl2sql.module.metadata.JdbcMetadataSyncService;
import com.gdufe.nl2sql.module.metadata.MetadataModels.RegisterSqliteRequest;
import com.gdufe.nl2sql.module.metadata.MetadataRepository;
import com.gdufe.nl2sql.module.workflow.QueryWorkflowEngine;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.EvalSingleRequest;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryExecutionResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Academic ablation & benchmark evaluation endpoint (S/E/R toggles, FK/mode sub-ablations,
 * anti-leakage excludeQuestionId, and read-only SQLite benchmark registration).
 */
@RestController
@RequestMapping("/api/v1/eval")
public class EvalController {

    private final QueryWorkflowEngine workflowEngine;
    private final MetadataRepository metadataRepository;
    private final JdbcMetadataSyncService syncService;
    private final LuceneHybridRetrievalService retrievalService;

    public EvalController(
            QueryWorkflowEngine workflowEngine,
            MetadataRepository metadataRepository,
            JdbcMetadataSyncService syncService,
            LuceneHybridRetrievalService retrievalService
    ) {
        this.workflowEngine = workflowEngine;
        this.metadataRepository = metadataRepository;
        this.syncService = syncService;
        this.retrievalService = retrievalService;
    }

    @PostMapping("/run-single")
    public ApiResult<QueryExecutionResponse> runSingle(
            HttpServletRequest request,
            @Valid @RequestBody EvalSingleRequest body
    ) {
        UserProfile admin = JwtAuthInterceptor.requireAdmin(request);
        Long dbId = body.databaseId();
        if (dbId == null) {
            String code = body.resolvedDbCode();
            if (code == null) {
                throw ApiException.badRequest("必须提供 databaseId 或 dbCode/databaseCode");
            }
            dbId = metadataRepository.requireInternalByCode(code).id();
        }
        QueryExecutionResponse response = workflowEngine.execute(
                admin.id(),
                dbId,
                body.question(),
                body.toOptions()
        );
        return ApiResult.ok(response);
    }

    @PostMapping("/register-sqlite")
    public ApiResult<Map<String, Object>> registerSqlite(
            HttpServletRequest request,
            @Valid @RequestBody RegisterSqliteRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        Path sqlitePath = Path.of(body.sqlitePath().trim()).toAbsolutePath().normalize();
        String lower = sqlitePath.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!Files.isRegularFile(sqlitePath) || !(lower.endsWith(".sqlite") || lower.endsWith(".db"))) {
            throw ApiException.badRequest("无效的只读 SQLite 文件路径（需为已存在的 .sqlite 或 .db 文件）: " + sqlitePath);
        }
        Long dbId = metadataRepository.upsertSqliteDatabase(
                body.dbCode(),
                body.dbName(),
                sqlitePath.toString().replace('\\', '/'),
                body.description()
        );
        int syncedTables = syncService.syncDatabase(dbId);
        boolean shouldRebuild = body.rebuildIndex() == null || body.rebuildIndex();
        String activeSnapshot = null;
        if (shouldRebuild) {
            IndexSnapshot snap = retrievalService.rebuildSchemaIndex(dbId);
            activeSnapshot = snap.versionTag();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("databaseId", dbId);
        out.put("dbCode", body.dbCode().trim());
        out.put("syncedTables", syncedTables);
        out.put("activeSnapshot", activeSnapshot);
        return ApiResult.ok(out);
    }

    @DeleteMapping("/databases/{dbCode}")
    public ApiResult<Map<String, Object>> deleteRegisteredDatabase(
            HttpServletRequest request,
            @PathVariable("dbCode") String dbCode
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        Long dbId = metadataRepository.deleteRegisteredDatabase(dbCode);
        return ApiResult.ok(Map.of("databaseId", dbId, "dbCode", dbCode, "deleted", true));
    }
}
