package com.gdufe.nl2sql.module.metadata;

import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.IndexSnapshot;
import com.gdufe.nl2sql.module.knowledge.LuceneHybridRetrievalService;
import com.gdufe.nl2sql.module.metadata.MetadataModels.BusinessRule;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInfo;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseSchemaTree;
import com.gdufe.nl2sql.module.metadata.MetadataModels.SaveRuleRequest;
import com.gdufe.nl2sql.module.metadata.MetadataModels.UpdateColumnRequest;
import com.gdufe.nl2sql.module.metadata.MetadataModels.UpdateTableRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class DatabaseMetaController {

    private final MetadataRepository metadataRepository;
    private final JdbcMetadataSyncService syncService;
    private final LuceneHybridRetrievalService retrievalService;

    public DatabaseMetaController(
            MetadataRepository metadataRepository,
            JdbcMetadataSyncService syncService,
            LuceneHybridRetrievalService retrievalService
    ) {
        this.metadataRepository = metadataRepository;
        this.syncService = syncService;
        this.retrievalService = retrievalService;
    }

    @GetMapping("/databases")
    public ApiResult<List<DatabaseInfo>> listDatabases() {
        return ApiResult.ok(metadataRepository.listDatabases());
    }

    @PostMapping("/databases/{id}/sync")
    public ApiResult<Map<String, Object>> syncDatabase(
            HttpServletRequest request,
            @PathVariable("id") Long databaseId
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        int syncedTables = syncService.syncDatabase(databaseId);
        IndexSnapshot snapshot = retrievalService.rebuildSchemaIndex(databaseId);
        return ApiResult.ok(Map.of(
                "databaseId", databaseId,
                "syncedTables", syncedTables,
                "activeSnapshot", snapshot.versionTag()
        ));
    }

    @GetMapping("/databases/{id}/schema")
    public ApiResult<DatabaseSchemaTree> getSchemaTree(@PathVariable("id") Long databaseId) {
        return ApiResult.ok(metadataRepository.getSchemaTree(databaseId));
    }

    @PutMapping("/metadata/tables/{tableId}")
    public ApiResult<Map<String, Object>> updateTable(
            HttpServletRequest request,
            @PathVariable("tableId") Long tableId,
            @RequestBody UpdateTableRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        Long databaseId = metadataRepository.updateTable(tableId, body);
        IndexSnapshot snapshot = retrievalService.rebuildSchemaIndex(databaseId);
        return ApiResult.ok(Map.of(
                "tableId", tableId,
                "databaseId", databaseId,
                "updated", true,
                "activeSnapshot", snapshot.versionTag()
        ));
    }

    @PutMapping("/metadata/columns/{columnId}")
    public ApiResult<Map<String, Object>> updateColumn(
            HttpServletRequest request,
            @PathVariable("columnId") Long columnId,
            @RequestBody UpdateColumnRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        Long databaseId = metadataRepository.updateColumn(columnId, body);
        IndexSnapshot snapshot = retrievalService.rebuildSchemaIndex(databaseId);
        return ApiResult.ok(Map.of(
                "columnId", columnId,
                "databaseId", databaseId,
                "updated", true,
                "activeSnapshot", snapshot.versionTag()
        ));
    }

    @GetMapping("/databases/{id}/rules")
    public ApiResult<List<BusinessRule>> listBusinessRules(@PathVariable("id") Long databaseId) {
        return ApiResult.ok(metadataRepository.listBusinessRules(databaseId));
    }

    @PostMapping("/databases/{id}/rules")
    public ApiResult<BusinessRule> createRule(
            HttpServletRequest request,
            @PathVariable("id") Long databaseId,
            @Valid @RequestBody SaveRuleRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        BusinessRule created = metadataRepository.createRule(databaseId, body);
        retrievalService.rebuildSchemaIndex(databaseId);
        return ApiResult.ok(created);
    }

    @DeleteMapping("/rules/{ruleId}")
    public ApiResult<Map<String, Object>> deleteRule(
            HttpServletRequest request,
            @PathVariable("ruleId") Long ruleId
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        Long databaseId = metadataRepository.deleteRule(ruleId);
        IndexSnapshot snapshot = retrievalService.rebuildSchemaIndex(databaseId);
        return ApiResult.ok(Map.of(
                "ruleId", ruleId,
                "databaseId", databaseId,
                "deleted", true,
                "activeSnapshot", snapshot.versionTag()
        ));
    }
}
