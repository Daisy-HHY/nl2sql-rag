package com.gdufe.nl2sql.module.query;

import com.gdufe.nl2sql.common.ApiResult;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import com.gdufe.nl2sql.module.auth.JwtAuthInterceptor;
import com.gdufe.nl2sql.module.workflow.QueryWorkflowEngine;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryExecutionResponse;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryHistorySummary;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.QueryRequest;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.WorkflowOptions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/queries")
public class QueryController {

    private final QueryWorkflowEngine workflowEngine;
    private final QueryRepository queryRepository;

    public QueryController(QueryWorkflowEngine workflowEngine, QueryRepository queryRepository) {
        this.workflowEngine = workflowEngine;
        this.queryRepository = queryRepository;
    }

    @PostMapping
    public ApiResult<QueryExecutionResponse> runQuery(
            HttpServletRequest request,
            @Valid @RequestBody QueryRequest body
    ) {
        UserProfile user = JwtAuthInterceptor.requireUser(request);
        boolean enableSchema = body.enableSchemaRetrieval() == null || body.enableSchemaRetrieval();
        boolean enableExample = body.enableExampleRetrieval() == null || body.enableExampleRetrieval();
        boolean enableRepair = body.enableRepair() == null || body.enableRepair();
        int maxRepairs = body.maxRepairAttempts() == null
                ? (enableRepair ? 2 : 0)
                : body.maxRepairAttempts();
        WorkflowOptions options = new WorkflowOptions(
                enableSchema,
                enableExample,
                enableRepair,
                maxRepairs,
                null
        );
        QueryExecutionResponse response = workflowEngine.execute(
                user.id(),
                body.databaseId(),
                body.question(),
                options
        );
        return ApiResult.ok(response);
    }

    @GetMapping
    public ApiResult<List<QueryHistorySummary>> listHistory(
            @RequestParam(required = false) Long databaseId,
            @RequestParam(required = false) String status
    ) {
        return ApiResult.ok(queryRepository.listHistory(databaseId, status));
    }

    @GetMapping("/{queryId}")
    public ApiResult<QueryExecutionResponse> getQueryDetail(@PathVariable("queryId") Long queryId) {
        return ApiResult.ok(queryRepository.findDetailById(queryId));
    }
}
