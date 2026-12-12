package com.computenexus.dto;

/**
 * CSV 导入回执中一行的处理结果。
 *
 * <p>{@code status} 取值：{@code REGISTERED} 已登记（新方案与报价入库）、
 * {@code DUPLICATE} 原样重复（返回已有报价编号）、{@code REJECTED} 拒绝（给出错误码与原因）。
 * 拒绝行的 {@code offerId} 与 {@code quoteId} 为空，该行原数据不写入。
 */
public class CsvImportRowResult {

    /** 数据行序号，从 1 开始，不含表头。 */
    private final int rowNumber;

    private final String status;

    private final Long offerId;

    private final Long quoteId;

    private final String errorCode;

    private final String message;

    private CsvImportRowResult(int rowNumber, String status, Long offerId, Long quoteId,
                               String errorCode, String message) {
        this.rowNumber = rowNumber;
        this.status = status;
        this.offerId = offerId;
        this.quoteId = quoteId;
        this.errorCode = errorCode;
        this.message = message;
    }

    public static CsvImportRowResult registered(int rowNumber, boolean duplicate, long offerId, long quoteId) {
        return new CsvImportRowResult(rowNumber, duplicate ? "DUPLICATE" : "REGISTERED",
                offerId, quoteId, null, null);
    }

    public static CsvImportRowResult rejected(int rowNumber, String errorCode, String message) {
        return new CsvImportRowResult(rowNumber, "REJECTED", null, null, errorCode, message);
    }

    public int getRowNumber() {
        return rowNumber;
    }

    public String getStatus() {
        return status;
    }

    public Long getOfferId() {
        return offerId;
    }

    public Long getQuoteId() {
        return quoteId;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getMessage() {
        return message;
    }
}
