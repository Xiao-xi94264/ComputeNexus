package com.computenexus.service;

import com.computenexus.domain.TeamMembership;

/**
 * 直接添加团队成员的结果，供控制层区分新建与幂等命中：
 * {@code created = true} 表示本次新建了 ACTIVE 关系，{@code false} 表示目标状态已达成、返回既有关系。
 *
 * @param membership 当前有效的团队成员关系
 * @param username   库内规范写法的用户名，不原样回显请求的大小写
 * @param created    本次是否新建了成员关系
 */
public record MemberAdditionResult(TeamMembership membership, String username, boolean created) {
}
