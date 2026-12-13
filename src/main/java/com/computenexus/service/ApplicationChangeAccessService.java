package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import org.springframework.stereotype.Service;

/**
 * 申请变更的参与者与状态口径，提交入口、变更决策入口与随后的方案变更（7-9）共用。
 *
 * <p>提交人按规格第 1 节的「本人方案变更或追加预算审批」与第 2.2 节的接手口径判定：
 * 申请人本人，或成员离队后接手该申请的负责人。接手以经办人为准（ADR 0004），
 * 因此「经办人等于当前账号」即已接手；成员关系失效后原申请人不再可见该申请，
 * 提交与取消都由接手的负责人办理。
 *
 * <p>可追加状态按规格第 2.2 节：已批准或待费用确认。待审批没有批准额度可追加，
 * 已拒绝、已取消与已结算为终态；本票不校验已发生的租借，费用超额确认门槛见 7-5。
 *
 * <p>方案变更的准入按规格第 2.2 节「已批准且尚未租借时可提交方案变更」：只有已批准
 * 可以变更方案。待费用确认意味着费用已登记、租借已发生（规格 2.1），因此不在
 * 方案变更的准入状态内；已登记费用是租借发生的库内证据（08 票口径），状态判定随之覆盖。
 */
@Service
public class ApplicationChangeAccessService {

    private static final String SUBMITTER_REQUIRED_MESSAGE = "只有申请人或接手的负责人可以发起或取消变更";

    private static final String NOT_SUPPLEMENTABLE_MESSAGE = "申请当前状态不允许追加预算审批";

    private static final String NOT_OFFER_CHANGEABLE_MESSAGE = "只有已批准且尚未租借的申请可以变更方案";

    /**
     * 当前账号是否是该申请的提交人：申请人本人或接手该申请的经办人。
     */
    public boolean isSubmitter(ComputeApplication application, long accountId) {
        if (application.getApplicantAccountId() != null && application.getApplicantAccountId() == accountId) {
            return true;
        }
        return application.getHandlerAccountId() != null && application.getHandlerAccountId() == accountId;
    }

    /**
     * 要求调用者是提交人：可见但不是提交人时按无操作权限拒绝。
     *
     * @throws BizException 不是申请人或接手的负责人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}
     */
    public void requireSubmitter(ComputeApplication application, long accountId) {
        if (!isSubmitter(application, accountId)) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, SUBMITTER_REQUIRED_MESSAGE);
        }
    }

    /**
     * 要求申请处于可追加状态：已批准或待费用确认。
     *
     * @throws BizException 其余状态（含终态）返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}
     */
    public void requireSupplementable(ComputeApplication application) {
        ComputeApplicationStatus status = application.getStatus();
        if (status != ComputeApplicationStatus.APPROVED
                && status != ComputeApplicationStatus.PENDING_EXPENSE_CONFIRMATION) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, NOT_SUPPLEMENTABLE_MESSAGE);
        }
    }

    /**
     * 要求申请处于可变更方案状态：已批准且尚未租借。
     *
     * <p>尚未租借以申请状态为据：费用已登记即已进入待费用确认（规格 2.1），
     * 不再接受方案变更（规格 2.2「已批准且尚未租借时可提交方案变更」）。
     *
     * @throws BizException 其余状态返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}
     */
    public void requireOfferChangeable(ComputeApplication application) {
        if (application.getStatus() != ComputeApplicationStatus.APPROVED) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, NOT_OFFER_CHANGEABLE_MESSAGE);
        }
    }
}
