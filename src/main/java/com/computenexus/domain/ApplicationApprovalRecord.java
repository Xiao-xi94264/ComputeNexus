package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 审批记录（批准、退回、拒绝、取消共用的操作历史）：一次审批动作写一行，写入后不再更新。
 *
 * <p>字段沿用规格第 3 节：编号、算力申请、申请变更、操作编号、操作、审批人、负责人自审、
 * 批准金额、原因、记录时间。操作编号全局唯一（UUID，本票自定口径，经需求方确认），
 * 批准金额只在批准动作有值；申请变更关联列随 04 票建表，本票起由追加预算审批写入。
 */
public class ApplicationApprovalRecord {

    @Id
    private Long id;

    /** 所属算力申请。 */
    private Long applicationId;

    /** 关联的申请变更：申请本身的审批为空，追加预算审批记所属变更编号。 */
    private Long applicationChangeId;

    /** 操作编号：本次审批动作的唯一标识。 */
    private String operationNumber;

    /** 操作：审批动作取值。 */
    private ApplicationDecisionAction action;

    /** 操作人：执行本次动作的账号。审批动作是所属团队负责人，取消是原申请人。 */
    private Long approverAccountId;

    /** 负责人自审：审批人是否以负责人身份处理本人提交的申请；取消动作恒为否。 */
    private boolean ownerSelfReview;

    /** 批准金额：只在批准动作有值。 */
    private BigDecimal approvedAmount;

    /** 原因：拒绝、退回与取消必须记录；批准由对应票决定口径。 */
    private String reason;

    /** 记录时间。 */
    private Instant recordedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getApplicationId() {
        return applicationId;
    }

    public void setApplicationId(Long applicationId) {
        this.applicationId = applicationId;
    }

    public Long getApplicationChangeId() {
        return applicationChangeId;
    }

    public void setApplicationChangeId(Long applicationChangeId) {
        this.applicationChangeId = applicationChangeId;
    }

    public String getOperationNumber() {
        return operationNumber;
    }

    public void setOperationNumber(String operationNumber) {
        this.operationNumber = operationNumber;
    }

    public ApplicationDecisionAction getAction() {
        return action;
    }

    public void setAction(ApplicationDecisionAction action) {
        this.action = action;
    }

    public Long getApproverAccountId() {
        return approverAccountId;
    }

    public void setApproverAccountId(Long approverAccountId) {
        this.approverAccountId = approverAccountId;
    }

    public boolean isOwnerSelfReview() {
        return ownerSelfReview;
    }

    public void setOwnerSelfReview(boolean ownerSelfReview) {
        this.ownerSelfReview = ownerSelfReview;
    }

    public BigDecimal getApprovedAmount() {
        return approvedAmount;
    }

    public void setApprovedAmount(BigDecimal approvedAmount) {
        this.approvedAmount = approvedAmount;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
