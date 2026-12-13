package com.computenexus.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * 申请变更决策响应：处理后的变更、申请、本次审批记录与本次批准额度（规格第 4 节）。
 *
 * <p>批准额度是本次追加的差额，只在该变更被批准时产生；追加后的累计批准额度见
 * {@code application.approvedAmount}。申请附带适用快照与审批记录，与详情接口同源。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationChangeDecisionResponse(
        ApplicationChangeView change,
        ApplicationDetail application,
        ApplicationApprovalRecordView approvalRecord,
        BigDecimal approvedAmount) {
}
