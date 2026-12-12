package com.computenexus.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 算力申请聚合根（Spring Data JDBC 实体）：成员为团队项目提交的内部预算申请。
 *
 * <p>申请人与经办人分成两列：离队成员的申请由负责人接手时只改经办人，原申请人保留在历史记录中。
 * 批准金额在待审批时为空，批准后才有值。状态与记录时间在写入时确定，读取时原样返回。
 *
 * <p>项目名称与申请人用户名来自查询联表，仅用于展示，不是本表的列。
 */
public class ComputeApplication {

    @Id
    private Long id;

    /** 所属团队，决定申请由哪个团队的负责人审批。 */
    private Long teamId;

    /** 所属项目，归集在团队范围内。 */
    private Long projectId;

    /** 申请人：提交这笔申请的原始用户。 */
    private Long applicantAccountId;

    /** 经办人：当前负责处理这笔申请及后续登记的用户，初始等于申请人。 */
    private Long handlerAccountId;

    /** 算力租赁方案。 */
    private Long offerId;

    /** 申请金额。 */
    private BigDecimal requestedAmount;

    /** 批准金额；尚未批准时为空。 */
    private BigDecimal approvedAmount;

    /** 金额币种。 */
    private String currency;

    /** 租用时长，按小时保存。 */
    private BigDecimal rentalDurationHours;

    /** 状态，列名由字段名派生为 status。 */
    private ComputeApplicationStatus status;

    /** 记录时间。 */
    private Instant recordedAt;

    /** 展示用：所属项目名称，查询时联表取得。 */
    @Transient
    private String projectName;

    /** 展示用：申请人用户名，查询时联表取得。 */
    @Transient
    private String applicantUsername;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Long getApplicantAccountId() {
        return applicantAccountId;
    }

    public void setApplicantAccountId(Long applicantAccountId) {
        this.applicantAccountId = applicantAccountId;
    }

    public Long getHandlerAccountId() {
        return handlerAccountId;
    }

    public void setHandlerAccountId(Long handlerAccountId) {
        this.handlerAccountId = handlerAccountId;
    }

    public Long getOfferId() {
        return offerId;
    }

    public void setOfferId(Long offerId) {
        this.offerId = offerId;
    }

    public BigDecimal getRequestedAmount() {
        return requestedAmount;
    }

    public void setRequestedAmount(BigDecimal requestedAmount) {
        this.requestedAmount = requestedAmount;
    }

    public BigDecimal getApprovedAmount() {
        return approvedAmount;
    }

    public void setApprovedAmount(BigDecimal approvedAmount) {
        this.approvedAmount = approvedAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BigDecimal getRentalDurationHours() {
        return rentalDurationHours;
    }

    public void setRentalDurationHours(BigDecimal rentalDurationHours) {
        this.rentalDurationHours = rentalDurationHours;
    }

    public ComputeApplicationStatus getStatus() {
        return status;
    }

    public void setStatus(ComputeApplicationStatus status) {
        this.status = status;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }

    public String getProjectName() {
        return projectName;
    }

    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    public String getApplicantUsername() {
        return applicantUsername;
    }

    public void setApplicantUsername(String applicantUsername) {
        this.applicantUsername = applicantUsername;
    }
}
