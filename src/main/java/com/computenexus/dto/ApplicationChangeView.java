package com.computenexus.dto;

import com.computenexus.domain.ApplicationChange;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 申请变更视图：提交与审批响应、申请详情共用的单行展示。
 *
 * <p>追加金额只在追加预算类型有值；方案和报价快照编号只在方案变更类型有值
 * （7-9 接线），缺失时省略。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationChangeView(
        long changeId,
        long applicationId,
        String changeType,
        Long snapshotId,
        BigDecimal supplementalAmount,
        String status,
        String reason,
        Instant recordedAt) {

    public static ApplicationChangeView from(ApplicationChange change) {
        return new ApplicationChangeView(change.getId(), change.getApplicationId(),
                change.getChangeType() == null ? null : change.getChangeType().name(),
                change.getSnapshotId(), change.getSupplementalAmount(),
                change.getStatus() == null ? null : change.getStatus().name(),
                change.getReason(), change.getRecordedAt());
    }
}
