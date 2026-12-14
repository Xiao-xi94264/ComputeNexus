package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.BudgetAmountRules;
import com.computenexus.common.DomesticCurrency;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.ProjectBudget;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.ProjectBudgetUpdateRequest;
import com.computenexus.dto.ProjectBudgetView;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.ProjectBudgetRepository;
import com.computenexus.mapper.ProjectRepository;
import com.computenexus.mapper.TeamBudgetRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 项目上限配置与查询服务。
 *
 * <p>两个入口都先过 {@link TeamBudgetAccessGuard#requireProjectBudgetAccess}：项目预算只限所属团队负责人，
 * 然后校验项目归属，最后才校验金额与额度，避免对不可见的项目先返回金额校验结果。
 *
 * <p>项目上限与团队总预算相互独立：各项目共享团队总预算，项目上限合计可以高于团队总预算，
 * 配置项目上限不改动团队预算记录，因此团队可用预算保持不变（ADR 0015）。
 *
 * <p>降低上限的下限是该项目的已确认支出与已占用预算之和；新上限低于该下限时整体回滚，
 * 保留原上限与原剩余额度。金额精度与团队总预算共用 {@link BudgetAmountRules}。
 *
 * <p>新增项目预算保存人民币。历史项目预算缺少币种时沿用已固定的团队币种，
 * 历史项目和团队都未定币种时保留未知。
 */
@Service
public class ProjectBudgetService {

    private static final String PROJECT_NOT_FOUND_MESSAGE = "项目不存在或不属于该团队";

    private static final String PROJECT_BUDGET_NOT_FOUND_MESSAGE = "项目预算尚未配置";

    private static final String BUDGET_LIMIT_TOO_LOW_MESSAGE = "项目上限不得低于该项目已确认支出与已占用预算之和";

    private static final String LIMIT_LABEL = "项目上限";

    private final TeamBudgetAccessGuard accessGuard;

    private final ProjectBudgetRepository projectBudgetRepository;

    private final ProjectRepository projectRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    private final TeamBudgetRepository teamBudgetRepository;

    public ProjectBudgetService(TeamBudgetAccessGuard accessGuard,
                                ProjectBudgetRepository projectBudgetRepository,
                                ProjectRepository projectRepository,
                                BudgetOccupationRepository budgetOccupationRepository,
                                TeamBudgetRepository teamBudgetRepository) {
        this.accessGuard = accessGuard;
        this.projectBudgetRepository = projectBudgetRepository;
        this.projectRepository = projectRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
        this.teamBudgetRepository = teamBudgetRepository;
    }

    @Transactional(readOnly = true)
    public ProjectBudgetView readProjectBudget(Long teamId, Long projectId, Account account) {
        accessGuard.requireProjectBudgetAccess(teamId, account);
        requireProjectInTeam(teamId, projectId);
        ProjectBudget budget = projectBudgetRepository.findByTeamIdAndProjectId(teamId, projectId)
                .orElseThrow(() -> new BizException(ErrorCode.BUDGET_NOT_FOUND, PROJECT_BUDGET_NOT_FOUND_MESSAGE));
        String currency = teamBudgetRepository.findByTeamId(teamId)
                .map(TeamBudget::getCurrency).orElse(null);
        return ProjectBudgetView.of(budget, currency);
    }

    @Transactional
    public ProjectBudgetView configureLimit(Long teamId, Long projectId, Account account,
                                            ProjectBudgetUpdateRequest request) {
        accessGuard.requireProjectBudgetAccess(teamId, account);
        requireProjectInTeam(teamId, projectId);
        BigDecimal projectLimit = BudgetAmountRules.requireAmount(
                request == null ? null : request.projectLimit(), LIMIT_LABEL);

        // 和更正共用预算行锁，保存整行时使用锁定后的支出与占用。
        Optional<String> teamCurrency = budgetOccupationRepository.lockTeamBudget(teamId)
                .map(TeamBudget::getCurrency);
        Optional<ProjectBudget> existing = budgetOccupationRepository.lockProjectBudget(teamId, projectId);
        ProjectBudget budget;
        if (existing.isPresent()) {
            budget = existing.get();
            requireNotBelowUsed(budget, projectLimit);
            budget.setProjectLimit(projectLimit);
        } else {
            String currency = DomesticCurrency.requireCny(teamCurrency.orElse(DomesticCurrency.CNY),
                    ErrorCode.CURRENCY_MISMATCH);
            budget = new ProjectBudget(teamId, projectId, projectLimit);
            budget.setCurrency(currency);
        }
        return ProjectBudgetView.of(projectBudgetRepository.save(budget), teamCurrency.orElse(null));
    }

    /**
     * 项目归属校验：只认路径上团队名下的项目。属于其他团队、或不带团队归属的历史项目都不在本团队范围内，
     * 统一按 {@code 404 PROJECT_NOT_FOUND} 处理。
     */
    private void requireProjectInTeam(Long teamId, Long projectId) {
        boolean inTeam = projectId != null && projectRepository.findByIdAndTeamId(projectId, teamId).isPresent();
        if (!inTeam) {
            throw new BizException(ErrorCode.PROJECT_NOT_FOUND, PROJECT_NOT_FOUND_MESSAGE);
        }
    }

    private void requireNotBelowUsed(ProjectBudget budget, BigDecimal projectLimit) {
        if (projectLimit.compareTo(budget.usedBudget()) < 0) {
            throw new BizException(ErrorCode.BUDGET_LIMIT_TOO_LOW, BUDGET_LIMIT_TOO_LOW_MESSAGE);
        }
    }
}
