package com.gdufe.nl2sql.module.eval;

import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.metadata.MetadataRepository;
import com.gdufe.nl2sql.module.workflow.QueryWorkflowEngine;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.EvalSingleRequest;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryExecutionResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Academic ablation & benchmark evaluation endpoint (S/E/R toggles + anti-leakage excludeQuestionId).
 */
@RestController
@RequestMapping("/api/v1/eval")
public class EvalController {

    private final QueryWorkflowEngine workflowEngine;
    private final MetadataRepository metadataRepository;

    public EvalController(QueryWorkflowEngine workflowEngine, MetadataRepository metadataRepository) {
        this.workflowEngine = workflowEngine;
        this.metadataRepository = metadataRepository;
    }

    @PostMapping("/run-single")
    public ApiResult<QueryExecutionResponse> runSingle(
            HttpServletRequest request,
            @Valid @RequestBody EvalSingleRequest body
    ) {
        UserProfile admin = JwtAuthInterceptor.requireAdmin(request);
        Long dbId = body.databaseId();
        if (dbId == null) {
            if (body.dbCode() == null || body.dbCode().isBlank()) {
                throw ApiException.badRequest("必须提供 databaseId 或 dbCode");
            }
            dbId = metadataRepository.requireInternalByCode(body.dbCode().trim()).id();
        }
        QueryExecutionResponse response = workflowEngine.execute(
                admin.id(),
                dbId,
                body.question(),
                body.toOptions()
        );
        return ApiResult.ok(response);
    }
}
