package com.computenexus.budget;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.Result;
import com.computenexus.domain.Account;
import com.computenexus.dto.PageResponse;
import com.computenexus.service.CurrentAccountService;
import com.computenexus.service.TeamBudgetAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 预算流水门禁探针，只存在于测试源集。
 *
 * <p>预算流水查询（06 票）尚无正式处理器，本探针调用与正式入口相同的
 * {@link TeamBudgetAccessGuard#requireLedgerAccess}，验证负责人、成员、跨团队负责人
 * 与平台管理员在流水门禁上的实际结果；分页参数校验与流水数据属 06 票。
 *
 * <p>团队预算配置（02 票）已由正式 {@code PUT /api/v1/teams/{teamId}/budget} 接管，
 * 本类不再提供同路径映射，避免重复映射。06 票落地时删除本类。
 */
@RestController
@RequestMapping("/api/v1/teams")
public class BudgetGateTestController {

    private final CurrentAccountService currentAccountService;

    private final TeamBudgetAccessGuard accessGuard;

    public BudgetGateTestController(CurrentAccountService currentAccountService,
                                    TeamBudgetAccessGuard accessGuard) {
        this.currentAccountService = currentAccountService;
        this.accessGuard = accessGuard;
    }

    /**
     * 完整流水门禁探针：与 06 票的 GET /teams/{teamId}/budget-transactions 使用同一门禁。
     * 本票不建流水表，通过门禁后返回空页，仅证明读取范围。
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
