package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.TeamBudgetMemberView;
import com.computenexus.dto.TeamBudgetOwnerView;
import com.computenexus.dto.TeamBudgetView;
import com.computenexus.mapper.TeamBudgetRepository;
import com.computenexus.service.TeamBudgetAccessGuard.BudgetScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 团队预算读取服务。先过 {@link TeamBudgetAccessGuard}，再按身份裁剪响应字段：
 * 有效成员只取得可用预算与币种，负责人取得完整预算字段。
 */
@Service
public class TeamBudgetQueryService {

    private static final String BUDGET_NOT_FOUND_MESSAGE = "团队预算尚未配置";

    private final TeamBudgetAccessGuard accessGuard;

    private final TeamBudgetRepository teamBudgetRepository;

    public TeamBudgetQueryService(TeamBudgetAccessGuard accessGuard, TeamBudgetRepository teamBudgetRepository) {
        this.accessGuard = accessGuard;
        this.teamBudgetRepository = teamBudgetRepository;
    }

    @Transactional(readOnly = true)
    public TeamBudgetView readBudget(Long teamId, Account account) {
        BudgetScope scope = accessGuard.requireReadAccess(teamId, account);
        TeamBudget budget = teamBudgetRepository.findByTeamId(teamId)
                .orElseThrow(() -> new BizException(ErrorCode.BUDGET_NOT_FOUND, BUDGET_NOT_FOUND_MESSAGE));
        if (scope == BudgetScope.OWNER) {
            return new TeamBudgetOwnerView(budget.getCurrency(), budget.getTotalBudget(),
                    budget.getConfirmedExpense(), budget.getOccupiedBudget(), budget.availableBudget());
        }
        return new TeamBudgetMemberView(budget.getCurrency(), budget.availableBudget());
    }
}
