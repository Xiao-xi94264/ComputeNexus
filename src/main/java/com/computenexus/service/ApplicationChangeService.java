package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationChange;
import com.computenexus.domain.ApplicationChangeStatus;
import com.computenexus.domain.ApplicationChangeType;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.dto.ApplicationChangeRequest;
import com.computenexus.dto.ApplicationChangeView;
import com.computenexus.mapper.ApplicationChangeRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * 申请变更提交：已批准或待费用确认的申请可按追加预算提出一项待审批变更（规格 2.2、第 4 节）；
 * 已批准且尚未租借的申请可提出第三方平台、GPU 型号或卡数的方案变更（规格 2.2、ADR 0019）。
 *
 * <p>校验顺序（任一步失败即整体不写入）：申请编号合法；变动类型与类型专属入参合法（追加金额或
 * 变更后的方案编号，两类互斥）；原因必填；申请可见（不可见 404 {@code APPLICATION_NOT_FOUND}）；
 * 调用者是申请人或当前经办人（可见但不是提交人 403 {@code FORBIDDEN}）；申请处于该类型的
 * 准入状态（追加为已批准或待费用确认，方案变更要求已批准且尚未租借，其余状态
 * 409 {@code INVALID_TRANSITION}）；该申请没有待审批变更（有则 409 {@code CHANGE_PENDING}）。
 *
 * <p>提交人按规格第 1 节的「本人方案变更或追加预算审批」与第 2.2 节的接手口径：申请人本人，
 * 或成员离队后接手该申请的负责人（接手以经办人为准，见 ADR 0004）。
 *
 * <p>待审批名额的并发约束落在库层：{@code application_change.pending_application_id} 唯一，
 * 两个并发提交中只有先写入的一项成功，后到者按 {@code DuplicateKeyException} 转成
 * 409 {@code CHANGE_PENDING}，与先查后写的判定同一结果（规格第 5 节「待审批变更」）。
 *
 * <p>方案变更在提交时即写入新的方案和报价快照（ADR 0018：新方案与有效报价按提交当时取值落库），
 * 并经 {@code application_change.snapshot_id} 关联本次变更；变更批准前该快照不成为适用快照，
 * 原快照与原占用保持有效（09 票验收标准 1，见 {@link ApplicationSnapshotRepository}）。
 * 新方案的报价核对与币种口径沿用初次提交（{@link ApplicationProposalAssembler}）：
 * 报价待核验或已过期返回 409 {@code QUOTE_UPDATE_REQUIRED}，币种与团队固定币种不一致返回
 * 409 {@code CURRENCY_MISMATCH}，方案不存在返回 404 {@code OFFER_NOT_FOUND}（经需求方确认口径）。
 * 租用时长不变（规格 2.2 变更范围只有平台、型号与卡数），按申请现行时长估算新方案费用。
 */
@Service
public class ApplicationChangeService {

    private static final String CHANGE_TYPE_REQUIRED_MESSAGE = "变动类型不合法";

    private static final String AMOUNT_INVALID_MESSAGE = "追加金额必须是大于 0 且至多两位小数的金额";

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String AMOUNT_NOT_ACCEPTED_MESSAGE = "方案变更不接受追加金额";

    private static final String OFFER_ID_NOT_ACCEPTED_MESSAGE = "追加预算不接受方案编号";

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

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final ApplicationChangeAccessService applicationChangeAccessService;

    private final ApplicationProposalAssembler proposalAssembler;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final ClockProvider clockProvider;

    public ApplicationChangeService(ComputeApplicationRepository computeApplicationRepository,
                                    ApplicationChangeRepository applicationChangeRepository,
                                    ApplicationSnapshotRepository applicationSnapshotRepository,
                                    ApplicationChangeAccessService applicationChangeAccessService,
                                    ApplicationProposalAssembler proposalAssembler,
                                    ApplicationViewScope applicationViewScope,
                                    ApplicationRequestParser requestParser,
                                    ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationChangeRepository = applicationChangeRepository;
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.applicationChangeAccessService = applicationChangeAccessService;
        this.proposalAssembler = proposalAssembler;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.clockProvider = clockProvider;
    }

    /**
     * 提出一项申请变更（追加预算审批或方案变更），返回该项变更与其待审批状态。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          变动类型、追加金额或变更后的方案编号与原因
     * @param accountId        当前登录账号编号，不能由请求指定
     * @throws BizException 变动类型、追加金额、方案编号或原因不合法返回
     *                      {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但不是申请人或经办人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不处于该类型的准入状态返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      已有待审批变更（含并发提交）返回 {@link ErrorCode#CHANGE_PENDING}；
     *                      方案变更的新方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}，报价待核验或
     *                      已过期返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}，币种不一致返回
     *                      {@link ErrorCode#CURRENCY_MISMATCH}
     */
    @Transactional
    public ApplicationChangeView submit(String applicationIdRaw, ApplicationChangeRequest request, long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        ApplicationChangeType changeType = parseChangeType(request == null ? null : request.getChangeType());
        String reason = normalizeReason(request == null ? null : request.getReason());
        // 类型专属入参在读取任何记录前解析：非法输入按 422 拒绝，不触碰任何记录。
        BigDecimal supplementalAmount = null;
        Long changedOfferId = null;
        if (changeType == ApplicationChangeType.SUPPLEMENTAL_BUDGET) {
            supplementalAmount = parseSupplementalAmount(request == null ? null : request.getSupplementalAmount());
            rejectPresentOfferId(request);
        } else {
            changedOfferId = parseOfferId(request == null ? null : request.getOfferId());
            rejectPresentSupplementalAmount(request);
        }

        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        // 门禁先于写入：不可见的申请不透露状态，也不允许占用待审批名额。
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        applicationChangeAccessService.requireSubmitter(application, accountId);
        // 状态准入按类型分派：追加预算为已批准或待费用确认，方案变更要求已批准且尚未租借。
        if (changeType == ApplicationChangeType.SUPPLEMENTAL_BUDGET) {
            applicationChangeAccessService.requireSupplementable(application);
        } else {
            applicationChangeAccessService.requireOfferChangeable(application);
        }
        if (applicationChangeRepository.existsPendingByApplicationId(applicationId)) {
            throw changePending();
        }

        ApplicationChange change = new ApplicationChange();
        change.setApplicationId(applicationId);
        change.setChangeType(changeType);
        change.setReason(reason);
        change.setStatus(ApplicationChangeStatus.PENDING_APPROVAL);
        Instant now = clockProvider.now();
        change.setRecordedAt(now);
        if (changeType == ApplicationChangeType.SUPPLEMENTAL_BUDGET) {
            change.setSnapshotId(null);
            change.setSupplementalAmount(supplementalAmount);
        } else {
            change.setSupplementalAmount(null);
            change.setSnapshotId(insertChangeSnapshot(application, changedOfferId, now));
        }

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

    /**
     * 写入方案变更的方案和报价快照：按提交当时的新方案与有效报价落库（ADR 0018），
     * 修订序号接续该申请的既有版本；申请金额列记提交变更时的现行批准金额，
     * 使「预计总费用 − 批准金额」在单行快照内即可复核增额差额（经需求方确认口径）。
     *
     * @return 新快照主键
     */
    private long insertChangeSnapshot(ComputeApplication application, long changedOfferId, Instant now) {
        ApplicationProposalInput input = new ApplicationProposalInput(changedOfferId,
                application.getApprovedAmount(), application.getRentalDurationHours());
        ApplicationProposal proposal = proposalAssembler.resolve(input, application.getCurrency());
        int nextRevision = applicationSnapshotRepository.findMaxRevision(application.getId()) + 1;
        ApplicationSnapshot snapshot = proposalAssembler.snapshot(application.getId(), proposal,
                nextRevision, now);
        return applicationSnapshotRepository.insert(snapshot);
    }

    private ApplicationChangeType parseChangeType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(CHANGE_TYPE_REQUIRED_MESSAGE);
        }
        try {
            return ApplicationChangeType.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(CHANGE_TYPE_REQUIRED_MESSAGE);
        }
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

    /**
     * 解析方案变更的变更后方案编号：必须填写且为正整数。
     */
    private long parseOfferId(String raw) {
        return requestParser.positive(raw, OFFER_ID_MESSAGE);
    }

    /**
     * 方案变更不得携带追加金额：两类变更互斥，混带按输入不合法拒绝。
     */
    private void rejectPresentSupplementalAmount(ApplicationChangeRequest request) {
        if (request != null && request.getSupplementalAmount() != null && !request.getSupplementalAmount().isBlank()) {
            throw invalidInput(AMOUNT_NOT_ACCEPTED_MESSAGE);
        }
    }

    /**
     * 追加预算不得携带方案编号：两类变更互斥，混带按输入不合法拒绝。
     */
    private void rejectPresentOfferId(ApplicationChangeRequest request) {
        if (request != null && request.getOfferId() != null && !request.getOfferId().isBlank()) {
            throw invalidInput(OFFER_ID_NOT_ACCEPTED_MESSAGE);
        }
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
