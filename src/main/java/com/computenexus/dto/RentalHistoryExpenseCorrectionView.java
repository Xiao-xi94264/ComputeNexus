package com.computenexus.dto;

import com.computenexus.domain.ExpenseCorrection;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 团队租借记录详情中的一笔费用更正：变动前、变动后、差额、原因与本次更正的操作编号。
 *
 * <p>字段取规格第 3 节「费用更正记录」列出的可回查项（变动前、变动后、差额、原因、操作编号），
 * 加记录时间与更正记录编号用于按时间顺序串联轨迹。确认人属于负责人身份的记录，不在本人费用结果中展开。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RentalHistoryExpenseCorrectionView(
        long correctionId,
        String operationNumber,
        BigDecimal amountBefore,
        BigDecimal amountAfter,
        BigDecimal difference,
        String reason,
        Instant recordedAt) {

    /**
     * 从落库的更正记录装配视图：明细与列表共用这一份映射，不各写一份字段搬运。
     */
    public static RentalHistoryExpenseCorrectionView of(ExpenseCorrection correction) {
        return new RentalHistoryExpenseCorrectionView(correction.correctionId(), correction.operationNumber(),
                correction.amountBefore(), correction.amountAfter(), correction.difference(),
                correction.reason(), correction.recordedAt());
    }
}
