package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.BudgetTransaction;
import com.computenexus.dto.BudgetTransactionListItem;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.BudgetTransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 团队预算流水查询：负责人回查所属团队的预算变动历史。
 *
 * <p>读取范围复用 {@link TeamBudgetAccessGuard#requireLedgerAccess}：只允许所属团队负责人，
 * 有效成员返回 {@code 403 FORBIDDEN}，不在团队范围内（含其他团队负责人、平台管理员）
 * 统一 {@code 404 TEAM_NOT_FOUND}。
 *
 * <p>两个筛选值按可选过滤条件处理：{@code projectId} 取该项目的流水，{@code computeApplicationId}
 * 取该申请触发的流水。筛选不校验目标是否存在或属于哪个团队，团队范围始终由路径上的团队限定，
 * 因此其他团队的项目或申请编号只得到空页，不返回 {@code PROJECT_NOT_FOUND}、
 * 也不泄露记录是否存在（团队预算规格第 4 节本行只列 404 TEAM_NOT_FOUND 与 400 INVALID_INPUT；
 * 与 {@code GET /teams/{teamId}/applications} 的筛选口径一致）。
 *
 * <p>同一次批准写入的两条流水共用操作编号，按算力申请回查即得到可核对的团队与项目两级记录。
 */
@Service
public class BudgetTransactionQueryService {

    private static final String TEAM_ID_MESSAGE = "团队编号必须是正整数";

    private static final String PROJECT_ID_MESSAGE = "项目编号必须是正整数";

    private static final String COMPUTE_APPLICATION_ID_MESSAGE = "算力申请编号必须是正整数";

    private final TeamBudgetAccessGuard accessGuard;

    private final BudgetTransactionRepository budgetTransactionRepository;

    public BudgetTransactionQueryService(TeamBudgetAccessGuard accessGuard,
                                          BudgetTransactionRepository budgetTransactionRepository) {
        this.accessGuard = accessGuard;
        this.budgetTransactionRepository = budgetTransactionRepository;
    }

    /**
     * 查询所属团队的预算流水。
     *
     * <p>入参校验先于范围判定：非法编号或分页参数不读取任何流水。
     *
     * @param teamIdRaw             路径中的团队编号，必须是正整数
     * @param projectIdRaw          可选，按项目筛选，必须是正整数
     * @param computeApplicationIdRaw 可选，按触发的算力申请筛选，必须是正整数
     * @param page                  可选，页码，从 1 开始
     * @param pageSize              可选，单页条数，1 到 100
     * @param account               当前登录账号，只用于限定范围，不能由请求指定
     * @throws BizException 编号或分页参数非法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      不在所属团队范围内返回 {@link ErrorCode#TEAM_NOT_FOUND}；
     *                      可见但不是负责人返回 {@link ErrorCode#BUDGET_FORBIDDEN}
     */
    @Transactional(readOnly = true)
    public PageResponse<BudgetTransactionListItem> listTeamTransactions(String teamIdRaw, String projectIdRaw,
                                                                       String computeApplicationIdRaw,
                                                                       String page, String pageSize,
                                                                       Account account) {
        long teamId = parsePositiveNumber(teamIdRaw, TEAM_ID_MESSAGE);
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        Long projectFilter = optionalPositiveNumber(projectIdRaw, PROJECT_ID_MESSAGE);
        Long applicationFilter = optionalPositiveNumber(computeApplicationIdRaw, COMPUTE_APPLICATION_ID_MESSAGE);

        accessGuard.requireLedgerAccess(teamId, account);

        long totalItems = budgetTransactionRepository.countTeamTransactions(teamId, projectFilter, applicationFilter);
        List<BudgetTransactionListItem> items = budgetTransactionRepository
                .findTeamTransactions(teamId, projectFilter, applicationFilter,
                        pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(BudgetTransactionListItem::of)
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    private Long optionalPositiveNumber(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return parsePositiveNumber(raw, message);
    }

    private long parsePositiveNumber(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
        if (value < 1) {
            throw invalidInput(message);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
