package com.computenexus.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 费用登记（Spring Data JDBC 实体）：在已批准的算力申请下登记的实际租赁费用。
 *
 * <p>一笔算力申请至多一份费用登记。原登记人是首次提交费用的账号，登记人是最近一次提交或重提的账号。
 * 申请人始终由算力申请记录提供。
 *
 * <p>所属团队、所属项目与申请人来自算力申请，读取时联表取得，不是本表的列：
 * 团队与项目归属只在算力申请上保存一份，避免两处漂移。登记人用户名与所属团队的
 * 模拟业务数据标记同理，只用于展示与读取边界判定。
 */
public class Expense {

    @Id
    private Long id;

    /** 算力申请：一笔申请至多一份费用登记。 */
    private Long applicationId;

    /** 登记人：提交或重提这笔费用登记的用户。 */
    private Long registrarAccountId;

    /** 原登记人：首次提交这笔费用登记的用户；无法确认的历史登记为空。 */
    private Long originalRegistrarAccountId;

    /** 金额币种，沿用所属团队预算的币种。 */
    private String currency;

    /** 实际费用：本笔登记的费用合计。 */
    private BigDecimal actualAmount;

    /** 状态，列名由字段名派生为 status。 */
    private ExpenseStatus status;

    /** 确认人：确认本笔实际费用的所属团队负责人；待费用确认时为空。 */
    private Long confirmedByAccountId;

    /** 结算操作编号：本次结算与两条预算流水共用的编号；待费用确认时为空。 */
    private String operationNumber;

    /** 确认时间；待费用确认时为空。 */
    private Instant confirmedAt;

    /** 释放额度：结算时固化的「批准额度减去确认金额」，供同一操作编号重放原结果。 */
    private BigDecimal releasedAmount;

    /** 退回原因：负责人退回时保留的说明；重提后保留退回记录，未被退回过时为空。 */
    private String returnReason;

    /** 记录时间。 */
    private Instant recordedAt;

    /** 展示与范围判定用：所属团队，来自算力申请。 */
    @Transient
    private Long teamId;

    /** 范围判定用：算力申请的原申请人，来自算力申请。 */
    @Transient
    private Long applicantAccountId;

    /** 展示用：登记人用户名，查询时联表取得。 */
    @Transient
    private String registrarUsername;

    /** 展示用：所属团队是否为模拟业务数据，查询时联表取得。 */
    @Transient
    private boolean simulatedBusinessData;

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

    public Long getRegistrarAccountId() {
        return registrarAccountId;
    }

    public void setRegistrarAccountId(Long registrarAccountId) {
        this.registrarAccountId = registrarAccountId;
    }

    public Long getOriginalRegistrarAccountId() {
        return originalRegistrarAccountId;
    }

    public void setOriginalRegistrarAccountId(Long originalRegistrarAccountId) {
        this.originalRegistrarAccountId = originalRegistrarAccountId;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public BigDecimal getActualAmount() {
        return actualAmount;
    }

    public void setActualAmount(BigDecimal actualAmount) {
        this.actualAmount = actualAmount;
    }

    public ExpenseStatus getStatus() {
        return status;
    }

    public void setStatus(ExpenseStatus status) {
        this.status = status;
    }

    public Long getConfirmedByAccountId() {
        return confirmedByAccountId;
    }

    public void setConfirmedByAccountId(Long confirmedByAccountId) {
        this.confirmedByAccountId = confirmedByAccountId;
    }

    public String getOperationNumber() {
        return operationNumber;
    }

    public void setOperationNumber(String operationNumber) {
        this.operationNumber = operationNumber;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(Instant confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public BigDecimal getReleasedAmount() {
        return releasedAmount;
    }

    public void setReleasedAmount(BigDecimal releasedAmount) {
        this.releasedAmount = releasedAmount;
    }

    public String getReturnReason() {
        return returnReason;
    }

    public void setReturnReason(String returnReason) {
        this.returnReason = returnReason;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public void setRecordedAt(Instant recordedAt) {
        this.recordedAt = recordedAt;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }

    public Long getApplicantAccountId() {
        return applicantAccountId;
    }

    public void setApplicantAccountId(Long applicantAccountId) {
        this.applicantAccountId = applicantAccountId;
    }

    public String getRegistrarUsername() {
        return registrarUsername;
    }

    public void setRegistrarUsername(String registrarUsername) {
        this.registrarUsername = registrarUsername;
    }

    public boolean isSimulatedBusinessData() {
        return simulatedBusinessData;
    }

    public void setSimulatedBusinessData(boolean simulatedBusinessData) {
        this.simulatedBusinessData = simulatedBusinessData;
    }
}
