package com.computenexus.dto;

import java.util.List;

/**
 * 费用登记请求体：一笔申请的实测费用明细与已收集的凭证（规格第 4 节提交接口入参）。
 *
 * <p>登记人不来自请求体：以当前登录账号为准，且必须是该申请人或所属团队负责人（规格第 1 节）。
 * 币种也不来自请求体：沿用算力申请的币种，避免登记与申请出现两种币种。
 */
public class ExpenseSubmissionRequest {

    /** 费用明细：至少一项，实际费用等于全部明细之和。 */
    private List<ExpenseItemRequest> items;

    /** 费用凭证：可多张，同一链接只保存一次。 */
    private List<ExpenseEvidenceRequest> evidences;

    public List<ExpenseItemRequest> getItems() {
        return items;
    }

    public void setItems(List<ExpenseItemRequest> items) {
        this.items = items;
    }

    public List<ExpenseEvidenceRequest> getEvidences() {
        return evidences;
    }

    public void setEvidences(List<ExpenseEvidenceRequest> evidences) {
        this.evidences = evidences;
    }
}
