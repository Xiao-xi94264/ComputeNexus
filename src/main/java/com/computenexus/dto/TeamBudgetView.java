package com.computenexus.dto;

/**
 * 团队预算的读取结果。按当前账号在该团队内的身份分成两种视图：
 * 有效成员只取得可用预算与币种，团队负责人取得完整预算字段。
 */
public sealed interface TeamBudgetView permits TeamBudgetMemberView, TeamBudgetOwnerView {
}
