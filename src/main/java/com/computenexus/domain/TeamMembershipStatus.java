package com.computenexus.domain;

/**
 * 团队成员关系状态。取值沿用词汇表：有效成员、已退出、已移除、账号已禁用。
 * 只有 {@link #ACTIVE} 表示当前有效成员，其余状态都已失去所属团队的成员权限。
 */
public enum TeamMembershipStatus {

    /** 有效成员：当前在所属团队享有成员权限。 */
    ACTIVE,

    /** 已退出：普通成员主动离开团队。 */
    LEFT,

    /** 已移除：所属团队负责人移除了普通成员。 */
    REMOVED,

    /** 账号已禁用：账号停用后其普通成员权限失效。 */
    ACCOUNT_DISABLED
}
