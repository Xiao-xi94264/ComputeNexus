package com.computenexus.domain;

/**
 * 预算对象：一条预算流水对应的团队或项目。
 *
 * <p>取值沿用团队预算规格第 3 节：同一操作编号下分别写团队与项目两条流水。
 */
public enum BudgetObject {

    /** 团队预算：团队共享额度。 */
    TEAM,

    /** 项目预算：项目上限对应的额度。 */
    PROJECT
}
