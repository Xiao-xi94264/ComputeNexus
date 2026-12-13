package com.computenexus.dto;

/**
 * 算力申请重提请求体：退回后由原申请人给出更新后的方案、租用时长与申请金额。
 *
 * <p>规格第 4 节对重提接口的入参为「更新后的方案、租用时长及申请金额」，不含项目：
 * 重提只更新方案报价与金额，申请编号、项目与申请人沿用原申请（规格 2.1）。
 * 各字段先按字符串接收再由服务层统一解析，非法输入返回统一错误码，不使用容器默认错误页。
 */
public class ApplicationResubmissionRequest {

    /** 更新后的算力租赁方案编号，重提时其最新报价必须有效。 */
    private String offerId;

    /** 更新后的申请金额，最多两位小数。 */
    private String requestedAmount;

    /** 更新后的租用时长（小时），必须大于 0。 */
    private String rentalDurationHours;

    public String getOfferId() {
        return offerId;
    }

    public void setOfferId(String offerId) {
        this.offerId = offerId;
    }

    public String getRequestedAmount() {
        return requestedAmount;
    }

    public void setRequestedAmount(String requestedAmount) {
        this.requestedAmount = requestedAmount;
    }

    public String getRentalDurationHours() {
        return rentalDurationHours;
    }

    public void setRentalDurationHours(String rentalDurationHours) {
        this.rentalDurationHours = rentalDurationHours;
    }
}
