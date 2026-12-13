package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 申请变更（Spring Data JDBC 实体）：对已批准申请发起的方案变更或追加预算审批记录。
 *
 * <p>字段沿用规格第 3 节：编号、算力申请、变动类型、方案和报价快照、追加金额、原因、状态、
 * 记录时间。追加预算类型只填追加金额，方案和报价快照为空；方案变更类型反之，由 7-9 使用。
 *
 * <p>待审批名额由库层的 {@code pending_application_id}（待审批时为所属申请编号，其余为空）
 * 与其唯一约束保证，本实体不携带该列，避免调用方绕过状态流转直接改写名额。
 */
public class ApplicationChange {

    @Id
    private Long id;

    /** 所属算力申请。 */
    private Long applicationId;

    /** 变动类型：方案变更或追加预算审批。 */
    private ApplicationChangeType changeType;

    /** 关联的方案和报价快照；追加预算类型为空。 */
    private Long snapshotId;

    /** 追加金额：本次申请的额度差额；方案变更类型为空。 */
    private BigDecimal supplementalAmount;

    /** 原因：提交变更的说明。 */
    private String reason;

    /** 状态。 */
    private ApplicationChangeStatus status;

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

    public ApplicationChangeType getChangeType() {
        return changeType;
    }

    public void setChangeType(ApplicationChangeType changeType) {
        this.changeType = changeType;
    }

    public Long getSnapshotId() {
        return snapshotId;
    }

    public void setSnapshotId(Long snapshotId) {
        this.snapshotId = snapshotId;
    }

    public BigDecimal getSupplementalAmount() {
        return supplementalAmount;
    }

    public void setSupplementalAmount(BigDecimal supplementalAmount) {
        this.supplementalAmount = supplementalAmount;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public ApplicationChangeStatus getStatus() {
        return status;
    }

    public void setStatus(ApplicationChangeStatus status) {
        this.status = status;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
