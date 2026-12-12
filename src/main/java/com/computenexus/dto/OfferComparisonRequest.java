package com.computenexus.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 方案对比请求体：至多 20 条方案编号、可选的必须满足的条件、租用时长、计费用量、预算金额与币种。
 *
 * <p>编号列表必填，超出 20 条按规格第 5 节返回 {@code INVALID_INPUT}；
 * 服务层先检查数量、再按编号去重。时长与用量口径与 {@link CostEstimateRequest} 一致。
 * 预算金额与币种可选，但必须成对出现且金额大于 0，只用于同币种方案的预算筛选，
 * 不做汇率换算，也不读取团队预算。价格排名由后续票在同一响应上扩展，本类不接收。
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

    /** 用户本次输入的预算金额；与币种成对出现，提供时必须大于 0（规格第 4 节）。 */
    private BigDecimal budgetAmount;

    /** 预算金额的币种；与金额成对出现，只用于同币种方案的预算筛选，不做汇率换算。 */
    private String budgetCurrency;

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

    public BigDecimal getBudgetAmount() {
        return budgetAmount;
    }

    public void setBudgetAmount(BigDecimal budgetAmount) {
        this.budgetAmount = budgetAmount;
    }

    public String getBudgetCurrency() {
        return budgetCurrency;
    }

    public void setBudgetCurrency(String budgetCurrency) {
        this.budgetCurrency = budgetCurrency;
    }
}
