package com.gdufe.nl2sql.module.knowledge;

import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.FewShotExample;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.IndexSnapshot;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RebuildIndexRequest;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.SaveExampleRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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
        Long dbId = body == null ? null : body.databaseId();
        boolean rebuildExamples = body == null || body.rebuildExamples() == null || body.rebuildExamples();
        return ApiResult.ok(retrievalService.rebuildAllIndices(dbId, rebuildExamples));
    }
}
