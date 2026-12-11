package com.computenexus.budget;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.TeamBudgetRepository;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.TeamBudgetAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 本票专用的 HTTP 门禁探针，只存在于测试源集。
 *
 * <p>团队预算配置（02 票）与预算流水查询（06 票）尚无正式处理器，本票用这两个入口
 * 调用与正式入口相同的 {@link TeamBudgetAccessGuard}，验证未登录、成员、跨团队负责人
 * 与平台管理员在维护/流水门禁上的实际结果。PUT 探针通过门禁后只改团队总预算一条字段，
 * 不做额度下限、币种一致性与分页参数校验（均属后续票范围）。
 *
 * <p>正式处理器落地时删除本类；测试改打正式路径。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class BudgetGateTestController {

    private final CurrentAccountService currentAccountService;

    private final TeamBudgetAccessGuard accessGuard;

    private final TeamBudgetRepository teamBudgetRepository;

    public BudgetGateTestController(CurrentAccountService currentAccountService,
                                    TeamBudgetAccessGuard accessGuard,
                                    TeamBudgetRepository teamBudgetRepository) {
        this.currentAccountService = currentAccountService;
        this.accessGuard = accessGuard;
        this.teamBudgetRepository = teamBudgetRepository;
    }

    /**
     * 维护门禁探针：与 02 票的 PUT /teams/{teamId}/budget 使用同一门禁。
     * 只校验金额存在且非负，避免探针自身产生 500；额度下限与币种规则属 02 票。
     */
    @PutMapping("/{teamId}/budget")
    public ResponseEntity<Result<Map<String, Object>>> updateTotalBudget(@PathVariable Long teamId,
                                                                        @RequestBody Map<String, BigDecimal> body,
                                                                        HttpServletRequest request) {
        try {
            Account account = currentAccountService.requireCurrentAccount(request);
            accessGuard.requireMaintenanceAccess(teamId, account);
            BigDecimal totalBudget = body.get("totalBudget");
            if (totalBudget == null || totalBudget.signum() < 0) {
                throw new BizException(ErrorCode.INVALID_AMOUNT, "团队总预算必须是非负金额");
            }
            TeamBudget budget = teamBudgetRepository.findByTeamId(teamId)
                    .orElseThrow(() -> new BizException(ErrorCode.BUDGET_NOT_FOUND, "团队预算不存在"));
            budget.setTotalBudget(totalBudget);
            teamBudgetRepository.save(budget);
            return ResponseEntity.ok(Result.success(Map.of(
                    "teamId", teamId,
                    "totalBudget", budget.getTotalBudget())));
        } catch (BizException e) {
            return failure(e);
        }
    }

    /**
     * 完整流水门禁探针：与 06 票的 GET /teams/{teamId}/budget-transactions 使用同一门禁。
     * 本票不建流水表，通过门禁后返回空页，仅证明读取范围；分页参数校验属 06 票。
     */
    @GetMapping("/{teamId}/budget-transactions")
    public ResponseEntity<Result<PageResponse<Object>>> readTransactions(@PathVariable Long teamId,
                                                                        HttpServletRequest request) {
        try {
            Account account = currentAccountService.requireCurrentAccount(request);
            accessGuard.requireLedgerAccess(teamId, account);
            return ResponseEntity.ok(Result.success(new PageResponse<>(List.of(), 1, 20, 0, 0)));
        } catch (BizException e) {
            return failure(e);
        }
    }

    private <T> ResponseEntity<Result<T>> failure(BizException e) {
        ErrorCode errorCode = e.getErrorCode() == ErrorCode.UNAUTHORIZED
                ? ErrorCode.BUDGET_AUTH_REQUIRED
                : e.getErrorCode();
        HttpStatus status = HttpStatus.valueOf(errorCode.getHttpStatus());
        return ResponseEntity.status(status).body(Result.failure(errorCode, e.getMessage()));
    }
}
