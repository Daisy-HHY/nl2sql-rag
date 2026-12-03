package com.gdufe.nl2sql.module.system;

import com.gdufe.nl2sql.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/system")
public class SystemHealthController {

    @GetMapping("/health")
    public ApiResult<Map<String, Object>> health() {
        return ApiResult.ok(Map.of(
                "status", "UP",
                "javaVersion", Runtime.version().toString(),
                "appDatabase", "PostgreSQL 16",
                "targetReadOnlySupport", "SQLite (mode=ro&immutable=1) / PostgreSQL RO"
        ));
    }
}
