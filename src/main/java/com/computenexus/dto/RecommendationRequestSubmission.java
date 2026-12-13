package com.computenexus.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * 选型需求提交请求体：需求内容、可选必须满足的条件与排序偏好、租用时长、预算金额与币种。
 *
 * <p>必须满足的条件与排序偏好按用户提交的 JSON 结构原样保存：条件的语义只读取
 * {@code gpuCount}、{@code maxTotalCost} 与无法核实的显存、配套配置要求；排序偏好的
 * 语义由 {@link com.computenexus.service.RecommendationSortPreferences} 解释（03 票起），
 * 结构本身原样保存并返回。预算金额与币种必须成对出现；缺失时本票无法给出
 * 预算内推荐，按待补充保存。
 */
public class RecommendationRequestSubmission {

    /** 需求内容：用户对选型任务及使用条件的原始描述，必填。 */
    private String content;

    /** 必须满足的条件，可选的 JSON 对象；原样保存并返回。 */
    private JsonNode mustSatisfyConditions;

    /** 排序偏好，可选的 JSON 结构；原样保存并返回，本票不解释。 */
    private JsonNode sortPreferences;

    /** 租用时长（小时），可选；提供时必须大于 0，且最多两位小数。 */
    private BigDecimal rentalDurationHours;

    /** 预算金额；与币种成对出现，提供时必须大于 0。 */
    private BigDecimal budgetAmount;

    /** 预算金额的币种；与金额成对出现，不能为空白。 */
    private String currency;

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public JsonNode getMustSatisfyConditions() {
        return mustSatisfyConditions;
    }

    public void setMustSatisfyConditions(JsonNode mustSatisfyConditions) {
        this.mustSatisfyConditions = mustSatisfyConditions;
    }

    public JsonNode getSortPreferences() {
        return sortPreferences;
    }

    public void setSortPreferences(JsonNode sortPreferences) {
        this.sortPreferences = sortPreferences;
    }

    public BigDecimal getRentalDurationHours() {
        return rentalDurationHours;
    }

    public void setRentalDurationHours(BigDecimal rentalDurationHours) {
        this.rentalDurationHours = rentalDurationHours;
    }

    public BigDecimal getBudgetAmount() {
        return budgetAmount;
    }

    public void setBudgetAmount(BigDecimal budgetAmount) {
        this.budgetAmount = budgetAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }
}
