package com.computenexus.common;

/**
 * 业务异常。携带 {@link ErrorCode} 与原因，供上层按需捕获并转为 {@link Result}。
 * （全局异常处理器属后续票范围，本骨架票不实现。）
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
