package com.gdufe.nl2sql.common;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ApiResult<T>(
        int code,
        String message,
        T data,
        String requestId,
        String timestamp
) {
    public static <T> ApiResult<T> ok(T data) {
        return new ApiResult<>(
                200,
                "success",
                data,
                "req-" + UUID.randomUUID().toString().substring(0, 8),
                OffsetDateTime.now().toString()
        );
    }

    public static <T> ApiResult<T> error(int code, String message) {
        return new ApiResult<>(
                code,
                message,
                null,
                "req-" + UUID.randomUUID().toString().substring(0, 8),
                OffsetDateTime.now().toString()
        );
    }
}
