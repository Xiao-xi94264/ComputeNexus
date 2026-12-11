package com.computenexus.common;

/**
 * 统一错误码。code 用于接口返回，httpStatus 用于映射 HTTP 状态码。
 * 错误码口径见 .scratch/spec-review.md：400 / 401 / 403 / 404 / 409 / 422 等。
 */
public enum ErrorCode {

    SUCCESS("0", 200),
    BAD_REQUEST("400", 400),
    UNAUTHORIZED("401", 401),
    FORBIDDEN("403", 403),
    NOT_FOUND("404", 404),
    CONFLICT("409", 409),
    UNPROCESSABLE_ENTITY("422", 422),
    INTERNAL_ERROR("500", 500);

    private final String code;
    private final int httpStatus;

    ErrorCode(String code, int httpStatus) {
        this.code = code;
        this.httpStatus = httpStatus;
    }

    public String getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
