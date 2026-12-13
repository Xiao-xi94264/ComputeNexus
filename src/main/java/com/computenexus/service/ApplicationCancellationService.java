package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationDecisionAction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationCancellationRequest;
import com.computenexus.dto.ApplicationCancellationResponse;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * 算力申请取消（未批准分支）：原申请人取消本人待审批或待修改的申请。
 *
 * <p>权限口径（规格第 1、2.1 节与票面「有权操作的原申请人」）：申请不存在或超出查看范围返回
 * 404 {@code APPLICATION_NOT_FOUND}（与详情、重提、决策入口同口径）；可见但不是原申请人返回
 * 403 {@code FORBIDDEN}。团队负责人可以审批他人申请，但不能代他人取消未批准的申请；
 * 已批准申请的取消由负责人核实未租借后办理（规格 2.1），留给 7-8。成员关系失效后原申请人
 * 与申请不再有查看关系，按不可见 404 处理，随离队取消由团队成员处理票承接。
 *
 * <p>业务口径：只有待审批与待修改能被取消（规格 2.1「待审批或待修改｜取消｜转为已取消」）。
 * 已批准、已拒绝、已取消、待费用确认、已结算一律返回 409 {@code INVALID_TRANSITION}；
 * 已批准在本票不释放任何占用，避免出现「取消成功但额度未按 ADR 0017 释放」的中间状态。
 * 取消原因为必填（经需求方确认）：缺失或空白返回 422 {@code APPLICATION_INVALID_INPUT}，
 * 与拒绝、退回的强制口径一致，保证取消记录的原因可回查。
 *
 * <p>同一事务内：按数据库谓词把申请流转为已取消，再写一条取消记录（复用 V15 的
 * {@code approval_record}，操作为 {@code CANCEL}）。原申请编号、方案、金额、租用时长、
 * 申请人、经办人、记录时间与全部快照保持不变；未批准申请原先没有占用，因此两级预算占用、
 * 预算流水都保持原值，释放金额为零（规格 2.1「原先没有占用的申请不释放额度」）。
 *
 * <p>并发与重复：状态流转以读取时的状态为期望值（{@code WHERE id = ? AND status = ?}），
 * 读取与写入之间被并发改变时影响 0 行，整个事务回滚（含取消记录），不产生第二条记录。
 */
@Service
public class ApplicationCancellationService {

    private static final String REASON_REQUIRED_MESSAGE = "取消必须填写原因";

    private static final String APPLICANT_REQUIRED_MESSAGE = "只有原申请人可以取消该申请";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "申请当前状态不允许取消";

    /** 未批准申请原先没有占用，释放金额为零（规格 2.1）。 */
    private static final BigDecimal ZERO_RELEASED_AMOUNT = new BigDecimal("0.00");

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final ClockProvider clockProvider;

    public ApplicationCancellationService(ComputeApplicationRepository computeApplicationRepository,
                                          ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                          ApplicationViewScope applicationViewScope,
                                          ApplicationRequestParser requestParser,
                                          ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.clockProvider = clockProvider;
    }

    /**
     * 取消一笔待审批或待修改的申请，返回已取消的申请、本次取消记录与释放金额。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          取消原因
     * @param accountId        当前登录账号编号，必须等于原申请人；不能由请求指定
     * @throws BizException 原因缺失或空白返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在、超出查看范围或原申请人已失去查看权限返回
     *                      {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      不是原申请人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不是待审批或待修改（含重复取消与已批准）返回
     *                      {@link ErrorCode#APPLICATION_INVALID_TRANSITION}
     */
    @Transactional
    public ApplicationCancellationResponse cancel(String applicationIdRaw, ApplicationCancellationRequest request,
                                                  long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        // 入参先校验：与提交、重提、决策入口的既有顺序一致，非法输入不触碰任何记录。
        String reason = normalizeReason(request == null ? null : request.getReason());

        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        if (application.getApplicantAccountId() == null || application.getApplicantAccountId() != accountId) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, APPLICANT_REQUIRED_MESSAGE);
        }
        // 已批准、已拒绝与各终态都不能走未批准取消；获批取消由 7-8 在同一路径上按状态分派。
        if (!isUnapproved(application.getStatus())) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        // 流转由数据库谓词限定当前状态：读取与写入之间状态被并发改变时 0 行，
        // 整个事务回滚（含随后才写入的取消记录），不产生半条记录。
        int updated = computeApplicationRepository.updateStatusIfCurrent(applicationId,
                application.getStatus(), ComputeApplicationStatus.CANCELLED);
        if (updated == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        ApplicationApprovalRecord record = newCancellationRecord(applicationId, accountId, reason);
        record.setId(applicationApprovalRecordRepository.insert(record));

        ComputeApplication cancelled = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        // 附带该申请的全部审批记录：待修改申请取消后仍能看到此前的退回记录，与详情接口同源。
        return new ApplicationCancellationResponse(
                ApplicationDetail.from(cancelled, null,
                        applicationApprovalRecordRepository.findByApplicationId(applicationId)),
                ApplicationApprovalRecordView.from(record), ZERO_RELEASED_AMOUNT);
    }

    /**
     * 组装一条取消记录：办理人为原申请人，负责人自审恒为否（申请人取消不是负责人审批），
     * 取消不产生批准金额。
     */
    private ApplicationApprovalRecord newCancellationRecord(long applicationId, long accountId, String reason) {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(applicationId);
        record.setOperationNumber(UUID.randomUUID().toString());
        record.setAction(ApplicationDecisionAction.CANCEL);
        record.setApproverAccountId(accountId);
        record.setOwnerSelfReview(false);
        record.setApprovedAmount(null);
        record.setReason(reason);
        record.setRecordedAt(clockProvider.now());
        return record;
    }

    /** 可取消的状态：待审批与待修改（规格 2.1）。 */
    private boolean isUnapproved(ComputeApplicationStatus status) {
        return status == ComputeApplicationStatus.PENDING_APPROVAL
                || status == ComputeApplicationStatus.PENDING_REVISION;
    }

    private String normalizeReason(String raw) {
        String reason = raw == null ? null : raw.trim();
        if (reason == null || reason.isEmpty()) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_INPUT, REASON_REQUIRED_MESSAGE);
        }
        return reason;
    }
}
