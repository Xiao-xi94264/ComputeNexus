package com.computenexus.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 方案对比请求体：至多 20 条方案编号、可选的必须满足的条件、租用时长与计费用量。
 *
 * <p>编号列表必填，超出 20 条按规格第 5 节返回 {@code INVALID_INPUT}；
 * 服务层先检查数量、再按编号去重。时长与用量口径与 {@link CostEstimateRequest} 一致。
 * 价格排名与预算筛选所需字段（预算金额、币种）由后续票补充，本票不接收。
 */
public class OfferComparisonRequest {

    /** 参与对比的方案编号，必填；至多 20 条，同一编号去重后只展示一次。 */
    private List<String> offerIds;

    /** 用户明确提出必须满足的条件：CPU、内存、存储最低要求，均可选。 */
    private RequiredConditions requiredConditions;

    /** 租用时长（小时），可选；提供时必须大于 0。 */
    private BigDecimal durationHours;

    /** 计费用量：按卡为租用卡数，按整机为租用整机数；可选；提供时必须大于 0。 */
    private BigDecimal quantity;

    /** 用户明确提出的配套最低要求，原样回显；本票不解析方案配置做匹配。 */
    public static class RequiredConditions {

        /** CPU 最低要求，如「64 vCPU」。 */
        private String minCpu;

        /** 内存最低要求，如「512GB」。 */
        private String minMemory;

        /** 存储最低要求，如「2TB」。 */
        private String minStorage;

        public String getMinCpu() {
            return minCpu;
        }

        public void setMinCpu(String minCpu) {
            this.minCpu = minCpu;
        }

        public String getMinMemory() {
            return minMemory;
        }

        public void setMinMemory(String minMemory) {
            this.minMemory = minMemory;
        }

        public String getMinStorage() {
            return minStorage;
        }

        public void setMinStorage(String minStorage) {
            this.minStorage = minStorage;
        }
    }

    public List<String> getOfferIds() {
        return offerIds;
    }

    public void setOfferIds(List<String> offerIds) {
        this.offerIds = offerIds;
    }

    public RequiredConditions getRequiredConditions() {
        return requiredConditions;
    }

    public void setRequiredConditions(RequiredConditions requiredConditions) {
        this.requiredConditions = requiredConditions;
    }

    public BigDecimal getDurationHours() {
        return durationHours;
    }

    public void setDurationHours(BigDecimal durationHours) {
        this.durationHours = durationHours;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal quantity) {
        this.quantity = quantity;
    }
}
