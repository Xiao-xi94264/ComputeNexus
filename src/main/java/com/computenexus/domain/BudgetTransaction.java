package com.computenexus.domain;

import org.springframework.data.annotation.Id;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 预算流水（Spring Data JDBC 实体）：一次预算变动在团队或项目上的一行记录。
 *
 * <p>字段沿用团队预算规格第 3 节：编号、操作编号、团队、项目、算力申请、费用登记、预算对象、
 * 变动类型、变动前、变动后、记录时间。同一操作编号下的团队与项目两行成对写入，
 * 由 {@code (operation_no, budget_object)} 唯一约束防止同一变动重复记账。
 *
 * <p>费用登记关联只在结算与更正流水上有值，占用与取消释放流水为空。
 */
public class BudgetTransaction {

    @Id
    private Long id;

    /** 操作编号：关联同一次变动的团队与项目两行。 */
    private String operationNumber;

    /** 所属团队。 */
    private Long teamId;

    /** 所属项目。 */
    private Long projectId;

    /** 关联的算力申请；由申请触发的变动有值。 */
    private Long computeApplicationId;

    /** 关联的费用登记；结算与更正流水有值，占用与取消释放流水为空。 */
    private Long expenseId;

    private Long expenseCorrectionId;

    /** 预算对象：本行为团队或项目。 */
    private BudgetObject budgetObject;

    /** 变动类型：占用、释放、结算或更正。 */
    private BudgetChangeType changeType;

    /** 变动前该对象的占用或已确认支出。 */
    private BigDecimal amountBefore;

    /** 变动后该对象的占用或已确认支出。 */
    private BigDecimal amountAfter;

    /** 记录时间。 */
    private Instant recordedAt;

    /** 从关联申请或团队预算读取的币种。 */
    private String currency;

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BudgetTransaction() {
    }

    public BudgetTransaction(String operationNumber, Long teamId, Long projectId, Long computeApplicationId,
                             BudgetObject budgetObject, BudgetChangeType changeType,
                             BigDecimal amountBefore, BigDecimal amountAfter, Instant recordedAt) {
        this(operationNumber, teamId, projectId, computeApplicationId, null, budgetObject, changeType,
                amountBefore, amountAfter, recordedAt);
    }

    /**
     * 带费用登记关联的流水：结算与更正由费用登记触发，占用与取消释放不传该参数。
     */
    public BudgetTransaction(String operationNumber, Long teamId, Long projectId, Long computeApplicationId,
                             Long expenseId, BudgetObject budgetObject, BudgetChangeType changeType,
                             BigDecimal amountBefore, BigDecimal amountAfter, Instant recordedAt) {
        this.operationNumber = operationNumber;
        this.teamId = teamId;
        this.projectId = projectId;
        this.computeApplicationId = computeApplicationId;
        this.expenseId = expenseId;
        this.budgetObject = budgetObject;
        this.changeType = changeType;
        this.amountBefore = amountBefore;
        this.amountAfter = amountAfter;
        this.recordedAt = recordedAt;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getOperationNumber() {
        return operationNumber;
    }

    public void setOperationNumber(String operationNumber) {
        this.operationNumber = operationNumber;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Long getComputeApplicationId() {
        return computeApplicationId;
    }

    public void setComputeApplicationId(Long computeApplicationId) {
        this.computeApplicationId = computeApplicationId;
    }

    public Long getExpenseId() {
        return expenseId;
    }

    public void setExpenseId(Long expenseId) {
        this.expenseId = expenseId;
    }

    public Long getExpenseCorrectionId() {
        return expenseCorrectionId;
    }

    public void setExpenseCorrectionId(Long expenseCorrectionId) {
        this.expenseCorrectionId = expenseCorrectionId;
    }

    public BudgetObject getBudgetObject() {
        return budgetObject;
    }

    public void setBudgetObject(BudgetObject budgetObject) {
        this.budgetObject = budgetObject;
    }

    public BudgetChangeType getChangeType() {
        return changeType;
    }

    public void setChangeType(BudgetChangeType changeType) {
        this.changeType = changeType;
    }

    public BigDecimal getAmountBefore() {
        return amountBefore;
    }

    public void setAmountBefore(BigDecimal amountBefore) {
        this.amountBefore = amountBefore;
    }

    public BigDecimal getAmountAfter() {
        return amountAfter;
    }

    public void setAmountAfter(BigDecimal amountAfter) {
        this.amountAfter = amountAfter;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }
}
