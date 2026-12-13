package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationChange;
import com.computenexus.domain.ApplicationChangeStatus;
import com.computenexus.domain.ApplicationChangeType;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.dto.ApplicationChangeRequest;
import com.computenexus.dto.ApplicationChangeView;
import com.computenexus.mapper.ApplicationChangeRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * 申请变更提交：已批准或待费用确认的申请可按追加预算提出一项待审批变更（规格 2.2、第 4 节）。
 *
 * <p>校验顺序（任一步失败即整体不写入）：申请编号合法；变动类型与追加金额合法；原因必填；
 * 申请可见（不可见 404 {@code APPLICATION_NOT_FOUND}）；调用者是申请人或当前经办人
 * （可见但不是提交人 403 {@code FORBIDDEN}）；申请处于已批准或待费用确认（其余状态
 * 409 {@code INVALID_TRANSITION}）；该申请没有待审批变更（有则 409 {@code CHANGE_PENDING}）。
 *
 * <p>提交人按规格第 1 节的「本人方案变更或追加预算审批」与第 2.2 节的接手口径：申请人本人，
 * 或成员离队后接手该申请的负责人（接手以经办人为准，见 ADR 0004）。
 *
 * <p>待审批名额的并发约束落在库层：{@code application_change.pending_application_id} 唯一，
 * 两个并发提交中只有先写入的一项成功，后到者按 {@code DuplicateKeyException} 转成
 * 409 {@code CHANGE_PENDING}，与先查后写的判定同一结果（规格第 5 节「待审批变更」）。
 *
 * <p>本票只受理追加预算类型：方案变更的入参、快照联动与报价核对留给 7-9，
 * 请求 {@link ApplicationChangeType#OFFER_CHANGE} 返回 422 {@code INVALID_INPUT}。
 */
@Service
public class ApplicationChangeService {

    private static final String CHANGE_TYPE_REQUIRED_MESSAGE = "变动类型不合法";

    private static final String CHANGE_TYPE_NOT_SUPPORTED_MESSAGE = "该变动类型暂未支持";

    private static final String AMOUNT_INVALID_MESSAGE = "追加金额必须是大于 0 且至多两位小数的金额";

    private static final String REASON_REQUIRED_MESSAGE = "提交申请变更必须填写原因";

    private static final String CHANGE_PENDING_MESSAGE = "该申请已有待审批的变更";

    private static final String CHANGE_WRITE_FAILED_MESSAGE = "申请变更写入后读取失败";

    /** 与 {@code application_change.reason} 的列宽一致。 */
    private static final int REASON_MAX_LENGTH = 500;

    /** {@code DECIMAL(12, 2)} 允许的最大整数位数。 */
    private static final int MAX_INTEGER_DIGITS = 10;

    private static final int AMOUNT_SCALE = 2;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationChangeRepository applicationChangeRepository;

    private final ApplicationChangeAccessService applicationChangeAccessService;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final ClockProvider clockProvider;

    public ApplicationChangeService(ComputeApplicationRepository computeApplicationRepository,
                                    ApplicationChangeRepository applicationChangeRepository,
                                    ApplicationChangeAccessService applicationChangeAccessService,
                                    ApplicationViewScope applicationViewScope,
                                    ApplicationRequestParser requestParser,
                                    ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationChangeRepository = applicationChangeRepository;
        this.applicationChangeAccessService = applicationChangeAccessService;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.clockProvider = clockProvider;
    }

    /**
     * 提出一项追加预算审批，返回该项变更与其待审批状态。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          变动类型、追加金额与原因
     * @param accountId        当前登录账号编号，不能由请求指定
     * @throws BizException 变动类型、追加金额或原因不合法返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但不是申请人或经办人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不是已批准或待费用确认返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      已有待审批变更（含并发提交）返回 {@link ErrorCode#CHANGE_PENDING}
     */
    @Transactional
    public ApplicationChangeView submit(String applicationIdRaw, ApplicationChangeRequest request, long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        ApplicationChangeType changeType = parseChangeType(request == null ? null : request.getChangeType());
        BigDecimal supplementalAmount = parseSupplementalAmount(request == null ? null : request.getSupplementalAmount());
        String reason = normalizeReason(request == null ? null : request.getReason());

        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        // 门禁先于写入：不可见的申请不透露状态，也不允许占用待审批名额。
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        applicationChangeAccessService.requireSubmitter(application, accountId);
        applicationChangeAccessService.requireSupplementable(application);
        if (applicationChangeRepository.existsPendingByApplicationId(applicationId)) {
            throw changePending();
        }

        ApplicationChange change = new ApplicationChange();
        change.setApplicationId(applicationId);
        change.setChangeType(changeType);
        change.setSnapshotId(null);
        change.setSupplementalAmount(supplementalAmount);
        change.setReason(reason);
        change.setStatus(ApplicationChangeStatus.PENDING_APPROVAL);
        Instant now = clockProvider.now();
        change.setRecordedAt(now);

        long changeId;
        try {
            changeId = applicationChangeRepository.insert(change);
        } catch (DuplicateKeyException e) {
            // 并发提交：唯一约束把第二项挡在库层，整体回滚后按待审批名额冲突拒绝。
            throw changePending();
        }
        ApplicationChange saved = applicationChangeRepository.findById(changeId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, CHANGE_WRITE_FAILED_MESSAGE));
        return ApplicationChangeView.from(saved);
    }

    private ApplicationChangeType parseChangeType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(CHANGE_TYPE_REQUIRED_MESSAGE);
        }
        ApplicationChangeType changeType;
        try {
            changeType = ApplicationChangeType.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(CHANGE_TYPE_REQUIRED_MESSAGE);
        }
        // 本票只实现追加预算动作：方案变更的入参与快照联动留给 7-9。
        if (changeType != ApplicationChangeType.SUPPLEMENTAL_BUDGET) {
            throw invalidInput(CHANGE_TYPE_NOT_SUPPORTED_MESSAGE);
        }
        return changeType;
    }

    /**
     * 解析追加金额：必须填写、大于 0、至多两位小数，且能落在 {@code DECIMAL(12, 2)} 上。
     * 不四舍五入，避免静默改写提交值。
     */
    private BigDecimal parseSupplementalAmount(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(AMOUNT_INVALID_MESSAGE);
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(AMOUNT_INVALID_MESSAGE);
        }
        try {
            amount = amount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw invalidInput(AMOUNT_INVALID_MESSAGE);
        }
        if (amount.signum() <= 0 || amount.precision() - amount.scale() > MAX_INTEGER_DIGITS) {
            throw invalidInput(AMOUNT_INVALID_MESSAGE);
        }
        return amount;
    }

    private String normalizeReason(String raw) {
        String reason = raw == null ? null : raw.trim();
        if (reason == null || reason.isEmpty()) {
            throw invalidInput(REASON_REQUIRED_MESSAGE);
        }
        if (reason.length() > REASON_MAX_LENGTH) {
            throw invalidInput(REASON_REQUIRED_MESSAGE);
        }
        return reason;
    }

    private BizException changePending() {
        return new BizException(ErrorCode.CHANGE_PENDING, CHANGE_PENDING_MESSAGE);
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
