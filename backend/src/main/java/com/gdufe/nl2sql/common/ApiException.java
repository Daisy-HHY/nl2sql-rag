package com.gdufe.nl2sql.common;

public class ApiException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final int code;
    private final int httpStatus;

    public ApiException(int code, int httpStatus, String message) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
    }

    public int getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public static ApiException badRequest(String msg) {
        return new ApiException(40001, 400, msg);
    }

    public static ApiException unauthorized(String msg) {
        return new ApiException(40101, 401, msg);
    }

    public static ApiException forbidden(String msg) {
        return new ApiException(40301, 403, msg);
    }

    public static ApiException notFound(String msg) {
        return new ApiException(40401, 404, msg);
    }
}
