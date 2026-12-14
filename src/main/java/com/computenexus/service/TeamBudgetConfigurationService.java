package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.BudgetAmountRules;
import com.computenexus.common.DomesticCurrency;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.TeamBudgetOwnerView;
import com.computenexus.dto.TeamBudgetUpdateRequest;
import com.computenexus.dto.TeamBudgetView;
import com.computenexus.mapper.BudgetOccupationRepository;
import com.computenexus.mapper.TeamBudgetRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 团队预算配置服务。先过 {@link TeamBudgetAccessGuard#requireMaintenanceAccess}，
 * 再按「首次配置」与「后续配置」两条路径落库：
 *
 * <ul>
 *   <li>首次配置必须提供币种，币种在此时固定，已确认支出与已占用预算从零开始。</li>
 *   <li>后续配置沿用已固定币种，填入不同币种按 409 CURRENCY_MISMATCH 拒绝。</li>
 *   <li>新额度不得低于已确认支出与已占用预算之和，否则 409 BUDGET_LIMIT_TOO_LOW。</li>
 * </ul>
 *
 * <p>金额按规格第 5 节保留两位小数（与项目上限共用 {@link BudgetAmountRules}），
 * 校验与写入在同一事务内完成：任一步失败都保留原值。
 */
@Service
public class TeamBudgetConfigurationService {

    /** 币种按三位字母的货币代码处理，落库前统一大写。 */
    private static final Pattern CURRENCY_PATTERN = Pattern.compile("[A-Z]{3}");

    private static final String TOTAL_BUDGET_LABEL = "团队总预算";

    private static final String CURRENCY_REQUIRED_MESSAGE = "首次配置团队预算必须提供币种";

    private static final String CURRENCY_INVALID_MESSAGE = "币种必须是三位字母的货币代码";

    private static final String CURRENCY_MISMATCH_MESSAGE = "团队预算币种已固定，不能改写";

    private static final String BUDGET_LIMIT_TOO_LOW_MESSAGE = "团队总预算不得低于已确认支出与已占用预算之和";

    private final TeamBudgetAccessGuard accessGuard;

    private final TeamBudgetRepository teamBudgetRepository;

    private final BudgetOccupationRepository budgetOccupationRepository;

    public TeamBudgetConfigurationService(TeamBudgetAccessGuard accessGuard,
                                          TeamBudgetRepository teamBudgetRepository,
                                          BudgetOccupationRepository budgetOccupationRepository) {
        this.accessGuard = accessGuard;
        this.teamBudgetRepository = teamBudgetRepository;
        this.budgetOccupationRepository = budgetOccupationRepository;
    }

    @Transactional
    public TeamBudgetView configureBudget(Long teamId, Account account, TeamBudgetUpdateRequest request) {
        accessGuard.requireMaintenanceAccess(teamId, account);
        BigDecimal totalBudget = BudgetAmountRules.requireAmount(
                request == null ? null : request.totalBudget(), TOTAL_BUDGET_LABEL);
        String requestedCurrency = normalizeCurrency(request == null ? null : request.currency());

        // 和更正共用预算行锁，保存整行时使用锁定后的支出与占用。
        Optional<TeamBudget> existing = budgetOccupationRepository.lockTeamBudget(teamId);
        TeamBudget budget;
        if (existing.isPresent()) {
            budget = existing.get();
            if (requestedCurrency != null && !requestedCurrency.equals(budget.getCurrency())) {
                throw new BizException(ErrorCode.CURRENCY_MISMATCH, CURRENCY_MISMATCH_MESSAGE);
            }
            requireNotBelowUsed(budget, totalBudget);
            budget.setTotalBudget(totalBudget);
        } else {
            if (requestedCurrency == null) {
                throw new BizException(ErrorCode.INVALID_INPUT, CURRENCY_REQUIRED_MESSAGE);
            }
            budget = new TeamBudget(teamId,
                    DomesticCurrency.requireCny(requestedCurrency, ErrorCode.CURRENCY_MISMATCH), totalBudget);
        }

        return TeamBudgetOwnerView.of(teamBudgetRepository.save(budget));
    }

    /**
     * 币种归一：空白视为未提供；三位字母统一大写；其余格式按输入不合法拒绝。
     */
    private String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            return null;
        }
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        if (!CURRENCY_PATTERN.matcher(normalized).matches()) {
            throw new BizException(ErrorCode.INVALID_INPUT, CURRENCY_INVALID_MESSAGE);
        }
        return normalized;
    }

    private void requireNotBelowUsed(TeamBudget budget, BigDecimal totalBudget) {
        if (totalBudget.compareTo(budget.usedBudget()) < 0) {
            throw new BizException(ErrorCode.BUDGET_LIMIT_TOO_LOW, BUDGET_LIMIT_TOO_LOW_MESSAGE);
        }
    }
}
