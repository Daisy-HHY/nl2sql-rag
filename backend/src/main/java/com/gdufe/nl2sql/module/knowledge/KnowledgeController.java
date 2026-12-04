package com.gdufe.nl2sql.module.knowledge;

import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.FewShotExample;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.IndexSnapshot;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RebuildIndexRequest;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.SaveExampleRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {

    private final LuceneHybridRetrievalService retrievalService;

    public KnowledgeController(LuceneHybridRetrievalService retrievalService) {
        this.retrievalService = retrievalService;
    }

    @GetMapping("/examples")
    public ApiResult<List<FewShotExample>> listExamples(
            @RequestParam(required = false) String datasetSplit,
            @RequestParam(required = false) String sourceDbCode
    ) {
        return ApiResult.ok(retrievalService.listExamples(datasetSplit, sourceDbCode));
    }

    @PostMapping("/examples")
    public ApiResult<FewShotExample> createExample(
            HttpServletRequest request,
            @Valid @RequestBody SaveExampleRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        return ApiResult.ok(retrievalService.createExample(body));
    }

    @PutMapping("/examples/{id}")
    public ApiResult<FewShotExample> updateExample(
            HttpServletRequest request,
            @PathVariable("id") Long exampleId,
            @Valid @RequestBody SaveExampleRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        return ApiResult.ok(retrievalService.updateExample(exampleId, body));
    }

    @DeleteMapping("/examples/{id}")
    public ApiResult<Map<String, Object>> deleteExample(
            HttpServletRequest request,
            @PathVariable("id") Long exampleId
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        IndexSnapshot snapshot = retrievalService.deleteExample(exampleId);
        return ApiResult.ok(Map.of(
                "exampleId", exampleId,
                "deleted", true,
                "activeSnapshot", snapshot.versionTag()
        ));
    }

    @GetMapping("/indices/snapshots")
    public ApiResult<List<IndexSnapshot>> listSnapshots() {
        return ApiResult.ok(retrievalService.listSnapshots());
    }

    @PostMapping("/indices/rebuild")
    public ApiResult<List<IndexSnapshot>> rebuildIndices(
            HttpServletRequest request,
            @RequestBody(required = false) RebuildIndexRequest body
    ) {
        JwtAuthInterceptor.requireAdmin(request);
        if (body != null && body.indexType() != null && !body.indexType().isBlank()) {
            String type = body.indexType().trim().toUpperCase(Locale.ROOT);
            if ("EXAMPLE".equals(type)) {
                return ApiResult.ok(List.of(retrievalService.rebuildExampleIndex()));
            }
            if ("SCHEMA".equals(type)) {
                return ApiResult.ok(retrievalService.rebuildAllIndices(body.databaseId(), false));
            }
        }
        Long dbId = body == null ? null : body.databaseId();
        boolean rebuildExamples = body == null || body.rebuildExamples() == null || body.rebuildExamples();
        return ApiResult.ok(retrievalService.rebuildAllIndices(dbId, rebuildExamples));
    }
}
