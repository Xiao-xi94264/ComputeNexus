package com.computenexus.common;

/**
 * 统一错误码。code 用于接口返回，httpStatus 用于映射 HTTP 状态码。
 * 错误码口径见 .scratch/spec-review.md：400 / 401 / 403 / 404 / 409 / 422 等。
 * 通用码沿用 HTTP 状态数字；各功能规格第 4 节点名的业务错误码使用符号名，
 * 便于客户端在同状态码下精确区分失败原因（如 INVALID_INPUT 与 OFFER_NOT_FOUND）。
 */
public enum ErrorCode {

    SUCCESS("0", 200),
    BAD_REQUEST("400", 400),
    UNAUTHORIZED("401", 401),
    FORBIDDEN("403", 403),
    NOT_FOUND("404", 404),
    CONFLICT("409", 409),
    UNPROCESSABLE_ENTITY("422", 422),
    INTERNAL_ERROR("500", 500),

    /** 算力租赁方案：入参不合法（分页越界、编号非数字等）。 */
    INVALID_INPUT("INVALID_INPUT", 400),
    /** 算力租赁方案：指定编号的方案不存在。 */
    OFFER_NOT_FOUND("OFFER_NOT_FOUND", 404),
    /** 团队成员：按唯一用户名定位添加对象时，该用户名没有对应的已注册账号。 */
    USER_NOT_FOUND("USER_NOT_FOUND", 404);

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
