package com.computenexus.dto;

/**
 * 提交算力申请请求体：团队路径携带团队编号，请求体给出项目、算力租赁方案、
 * 租用时长与申请金额。
 *
 * <p>申请人不来自请求体：以当前登录账号为准（规格第 1 节，成员提交本人申请）。
 * 各字段先按字符串接收再由服务层统一解析，非法输入返回统一错误码，不使用容器默认错误页。
 */
public class ApplicationSubmissionRequest {

    /** 项目编号，必须属于路径上的团队。 */
    private String projectId;

    /** 算力租赁方案编号，提交时其最新报价必须有效。 */
    private String offerId;

    /** 申请金额，最多两位小数。 */
    private String requestedAmount;

    /** 租用时长（小时），必须大于 0。 */
    private String rentalDurationHours;

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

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
