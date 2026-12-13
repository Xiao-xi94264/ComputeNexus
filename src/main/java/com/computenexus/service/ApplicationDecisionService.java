package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationDecisionAction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.dto.ApplicationDecisionRequest;
import com.computenexus.dto.ApplicationDecisionResponse;
import com.computenexus.dto.ApplicationApprovalRecordView;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * 算力申请决策入口：批准、退回、拒绝共用同一入口、权限门禁、状态校验与审批记录写入，
 * 供 7-4 退回与 7-5 批准在各自票内接线（规格第 2.1 节）。
 *
 * <p>校验链（任一步失败即整体不写入，状态与预算保持原值）：动作取值合法；拒绝原因必填；
 * 复用 {@link ApplicationApprovalAccessService#requireApprover} 的审批门禁
 * （不可见 404、可见但非所属团队负责人 403）；共享状态校验要求申请处于待审批，
 * 已拒绝、已取消、已结算等终态对任何审批动作返回 409 {@code INVALID_TRANSITION}；
 * 拒绝与退回在同一事务内写入审批记录（审批人、原因、操作编号）并流转状态，预算保持原值
 * （规格 2.1：拒绝变已拒绝、退回变待修改，两者都不改变预算）。
 *
 * <p>退回与拒绝共用同一状态校验：只有待审批能被退回，待修改、已拒绝、已取消等状态返回
 * 409 {@code INVALID_TRANSITION}，因此退回后的申请不能重复退回，也不能被拒绝或批准。
 * 退回后由原申请人经 {@code PUT /applications/{id}/resubmission} 用原编号重提（规格 2.1）。
 *
 * <p>操作编号为本票自定口径（规格第 5 节「自定，待复核」，经需求方确认）：
 * 每次审批动作生成一个 UUID，审批记录表按其唯一。
 */
@Service
public class ApplicationDecisionService {

    private static final String ACTION_REQUIRED_MESSAGE = "动作取值不合法";

    private static final String REASON_REQUIRED_MESSAGE = "拒绝或退回必须填写原因";

    private static final String ACTION_NOT_SUPPORTED_MESSAGE = "该动作暂未支持";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "申请当前状态不允许该审批动作";

    private final ApplicationApprovalAccessService applicationApprovalAccessService;

    private final ApplicationRequestParser requestParser;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ClockProvider clockProvider;

    public ApplicationDecisionService(ApplicationApprovalAccessService applicationApprovalAccessService,
                                      ApplicationRequestParser requestParser,
                                      ComputeApplicationRepository computeApplicationRepository,
                                      ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                      ClockProvider clockProvider) {
        this.applicationApprovalAccessService = applicationApprovalAccessService;
        this.requestParser = requestParser;
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 处理一笔申请的审批动作，返回处理后的申请、本次审批记录与批准金额。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          动作与原因
     * @param accountId        当前登录账号编号，作为审批人；不能由请求指定
     * @throws BizException 动作缺失、未知或拒绝/退回原因为空返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在或超出查看范围返回 {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      可见但调用者不是所属团队负责人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不是待审批（含对终态或待修改的重复审批）返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      动作尚未接线（APPROVE）返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}
     */
    @Transactional
    public ApplicationDecisionResponse decide(String applicationIdRaw, ApplicationDecisionRequest request,
                                              long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        ApplicationDecisionAction action = parseAction(request == null ? null : request.getAction());
        String reason = normalizeReason(action, request == null ? null : request.getReason());

        // 门禁先于写入：复用 01 票审批门禁，不可见 404、可见但非负责人 403。
        ComputeApplication application =
                applicationApprovalAccessService.requireApprover(applicationId, accountId);

        // 共享状态校验：只有待审批能被退回或拒绝；待修改、终态（含已拒绝）的任何审批动作在此拒绝，
        // 7-5 批准接线后由同一校验保证已退回或已拒绝的申请不能被批准。
        requirePendingApproval(application);

        // 退回与拒绝已接线；批准按票面留给 7-5，在同一入口接入。
        ApplicationApprovalRecord record = switch (action) {
            case RETURN -> recordDecision(application, ApplicationDecisionAction.RETURN, accountId, reason,
                    ComputeApplicationStatus.PENDING_REVISION);
            case REJECT -> recordDecision(application, ApplicationDecisionAction.REJECT, accountId, reason,
                    ComputeApplicationStatus.REJECTED);
            default -> throw new BizException(ErrorCode.APPLICATION_INVALID_INPUT, ACTION_NOT_SUPPORTED_MESSAGE);
        };

        ComputeApplication handled = computeApplicationRepository.findById(application.getId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        // 内嵌申请带同一份本次审批记录，避免客户端从 application.approvalRecords 读到空列表。
        return new ApplicationDecisionResponse(ApplicationDetail.from(handled, null, List.of(record)),
                ApplicationApprovalRecordView.from(record), null);
    }

    /**
     * 写入一条审批记录并把申请流转到目标状态：退回转为待修改、拒绝转为已拒绝，
     * 两者都不改变预算（规格 2.1）。
     */
    private ApplicationApprovalRecord recordDecision(ComputeApplication application,
                                                    ApplicationDecisionAction action, long accountId,
                                                    String reason, ComputeApplicationStatus target) {
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(application.getId());
        record.setOperationNumber(UUID.randomUUID().toString());
        record.setAction(action);
        record.setApproverAccountId(accountId);
        record.setOwnerSelfReview(application.getApplicantAccountId() != null
                && application.getApplicantAccountId() == accountId);
        record.setReason(reason);
        record.setRecordedAt(clockProvider.now());
        record.setId(applicationApprovalRecordRepository.insert(record));

        // 流转由数据库谓词限定当前状态，读取与写入之间状态被并发改变时这里失败，
        // 整个事务回滚（含刚写入的审批记录），不产生半条记录。
        int updated = computeApplicationRepository.updateStatusIfCurrent(application.getId(),
                ComputeApplicationStatus.PENDING_APPROVAL, target);
        if (updated == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }
        return record;
    }

    private void requirePendingApproval(ComputeApplication application) {
        if (application.getStatus() != ComputeApplicationStatus.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }
    }

    private ApplicationDecisionAction parseAction(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
        try {
            return ApplicationDecisionAction.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw invalidInput(ACTION_REQUIRED_MESSAGE);
        }
    }

    private String normalizeReason(ApplicationDecisionAction action, String raw) {
        String reason = raw == null ? null : raw.trim();
        // 规格 2.1：拒绝或退回都要记录原因，两者沿用同一必填口径。
        if ((action == ApplicationDecisionAction.REJECT || action == ApplicationDecisionAction.RETURN)
                && (reason == null || reason.isEmpty())) {
            throw invalidInput(REASON_REQUIRED_MESSAGE);
        }
        return reason;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
