package com.computenexus.common;

/**
 * 业务异常。携带 {@link ErrorCode} 与原因，由全局异常处理器统一转为 {@link Result}。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
