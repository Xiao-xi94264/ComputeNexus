package com.computenexus.dto;

/**
 * 费用凭证请求条目：一张凭证的受控链接。
 *
 * <p>与读取结果的 {@link ExpenseEvidenceView} 同名同义，登记只接收链接，
 * 记录时间由服务端在写入时确定。
 */
public class ExpenseEvidenceRequest {

    /** 凭证链接，指向账单或截图等材料。 */
    private String evidenceUrl;

    public String getEvidenceUrl() {
        return evidenceUrl;
    }

    public void setEvidenceUrl(String evidenceUrl) {
        this.evidenceUrl = evidenceUrl;
    }
}
