package com.computenexus.dto;

import java.math.BigDecimal;

/**
 * 费用估算请求体：可选的租用时长与计费用量。
 *
 * <p>两个入参都可选：缺失时不报错，进入「已知费用与待确认项」分支。
 * 时长单位为小时，与计费方式的每小时单价对应；计费用量按计费方式解释：
 * 按卡为租用卡数，按整机为租用整机数。包装类型接收，缺省与越界由服务层统一校验。
 */
public class CostEstimateRequest {

    /** 租用时长（小时），可选；提供时必须大于 0。 */
    private BigDecimal durationHours;

    /** 计费用量：按卡为租用卡数，按整机为租用整机数；可选；提供时必须大于 0。 */
    private BigDecimal quantity;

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
