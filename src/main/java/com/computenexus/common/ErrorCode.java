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

    /** 团队预算：团队不存在，或当前账号不在该团队的预算查看范围内（不区分两者，避免探测团队）。 */
    TEAM_NOT_FOUND("TEAM_NOT_FOUND", 404),
    /** 团队预算：团队在查看范围内，但尚未配置团队预算。 */
    BUDGET_NOT_FOUND("BUDGET_NOT_FOUND", 404),
    /** 团队预算：未登录或会话无效（规格第 4 节）。 */
    BUDGET_AUTH_REQUIRED("AUTH_REQUIRED", 401),
    /** 团队预算：已登录，但不具备修改额度或读取完整流水的权限（规格第 4 节）。 */
    BUDGET_FORBIDDEN("FORBIDDEN", 403),
    /** 团队预算：金额为空、为负数或小数位超过两位（规格第 4 节）。 */
    INVALID_AMOUNT("INVALID_AMOUNT", 422),
    /** 团队预算：新额度低于已确认支出与已占用预算之和（规格第 4 节）。 */
    BUDGET_LIMIT_TOO_LOW("BUDGET_LIMIT_TOO_LOW", 409),
    /** 团队预算：已固定币种被改写（规格第 4 节）。 */
    CURRENCY_MISMATCH("CURRENCY_MISMATCH", 409);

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
