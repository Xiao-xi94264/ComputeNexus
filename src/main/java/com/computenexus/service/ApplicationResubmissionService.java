package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.dto.ApplicationResubmissionRequest;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * 算力申请重提：退回后由原申请人更新方案报价与申请金额，用原编号回到待审批。
 *
 * <p>权限口径（规格第 1、2.1 节与票面「仅允许原申请人重提处于待修改且仍有操作权限的申请」）：
 * 申请不存在或超出查看范围返回 404 {@code APPLICATION_NOT_FOUND}（与详情接口同口径）；
 * 可见但不是原申请人返回 403 {@code FORBIDDEN}。团队负责人可以审批他人申请，但不能代他人重提。
 * 「仍有操作权限」由 {@link ApplicationViewScope} 判定：成员关系失效后原申请人与申请不再有
 * 查看关系，按不可见处理，与成员离队后由负责人保留查阅权限的口径一致。
 *
 * <p>业务口径：只有待修改能被重提，其余状态（待审批、已拒绝、已取消等）返回
 * 409 {@code INVALID_TRANSITION}。入参校验、有效报价核对、币种一致性与估算沿用
 * {@link ApplicationProposalAssembler}，与初次提交共用同一套规则；报价待核验或已过期返回
 * 409 {@code QUOTE_UPDATE_REQUIRED}，方案不存在返回 404 {@code OFFER_NOT_FOUND}。
 * 币种核对以申请原币种为准：币种是团队固定币种且重提不改币种，因此重提后的快照与申请币种
 * 必然一致，不因预算配置在两次提交之间被改写而漂移。
 *
 * <p>同一事务内：按数据库谓词把申请从待修改流转回待审批并更新方案、金额与租用时长，
 * 再追加修订序号下一版快照。原申请编号、申请人、经办人、币种、记录时间、此前的快照与
 * 退回记录都保持不变；重提不产生预算占用（占用发生在批准，规格 2.1）。
 */
@Service
public class ApplicationResubmissionService {

    private static final String APPLICANT_REQUIRED_MESSAGE = "只有原申请人可以重提该申请";

    private static final String TRANSITION_NOT_ALLOWED_MESSAGE = "只有待修改的申请可以重提";

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ApplicationViewScope applicationViewScope;

    private final ApplicationRequestParser requestParser;

    private final ApplicationProposalAssembler proposalAssembler;

    private final ClockProvider clockProvider;

    public ApplicationResubmissionService(ComputeApplicationRepository computeApplicationRepository,
                                          ApplicationSnapshotRepository applicationSnapshotRepository,
                                          ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                          ApplicationViewScope applicationViewScope,
                                          ApplicationRequestParser requestParser,
                                          ApplicationProposalAssembler proposalAssembler,
                                          ClockProvider clockProvider) {
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.applicationViewScope = applicationViewScope;
        this.requestParser = requestParser;
        this.proposalAssembler = proposalAssembler;
        this.clockProvider = clockProvider;
    }

    /**
     * 重提一笔待修改的申请，返回回到待审批的申请、新一版快照与此前的审批记录。
     *
     * @param applicationIdRaw 路径中的申请编号；非法与不可见同按 404 处理
     * @param request          更新后的方案、租用时长与申请金额
     * @param accountId        当前登录账号编号，必须等于原申请人；不能由请求指定
     * @throws BizException 入参非法返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      申请不存在、超出查看范围或原申请人已失去查看权限返回
     *                      {@link ErrorCode#APPLICATION_NOT_FOUND}；
     *                      不是原申请人返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      申请不是待修改返回 {@link ErrorCode#APPLICATION_INVALID_TRANSITION}；
     *                      方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      报价待核验或已过期返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}；
     *                      报价币种与申请币种不一致返回 {@link ErrorCode#CURRENCY_MISMATCH}
     */
    @Transactional
    public ApplicationDetail resubmit(String applicationIdRaw, ApplicationResubmissionRequest request,
                                      long accountId) {
        long applicationId = requestParser.applicationId(applicationIdRaw);
        // 入参先校验：与初次提交、决策入口的既有顺序一致，非法输入不触碰任何记录。
        ApplicationProposalInput input = proposalAssembler.parseInputs(
                request == null ? null : request.getOfferId(),
                request == null ? null : request.getRequestedAmount(),
                request == null ? null : request.getRentalDurationHours());

        ComputeApplication application = computeApplicationRepository.findById(applicationId)
                .orElseThrow(requestParser::applicationNotFound);
        if (!applicationViewScope.canView(application, accountId)) {
            throw requestParser.applicationNotFound();
        }
        if (application.getApplicantAccountId() == null || application.getApplicantAccountId() != accountId) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, APPLICANT_REQUIRED_MESSAGE);
        }
        if (application.getStatus() != ComputeApplicationStatus.PENDING_REVISION) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        ApplicationProposal proposal = proposalAssembler.resolve(input, application.getCurrency());

        // 流转由数据库谓词限定当前状态：读取与写入之间状态被并发改变时 0 行，
        // 整个事务回滚（含随后才写入的快照），不产生半条记录。
        int updated = computeApplicationRepository.updateOfferAndStatusIfCurrent(applicationId,
                proposal.offer().getId(), proposal.requestedAmount(), proposal.rentalDurationHours(),
                ComputeApplicationStatus.PENDING_REVISION, ComputeApplicationStatus.PENDING_APPROVAL);
        if (updated == 0) {
            throw new BizException(ErrorCode.APPLICATION_INVALID_TRANSITION, TRANSITION_NOT_ALLOWED_MESSAGE);
        }

        // 追加修订序号下一版快照：此前的版本按原值保留，供回查退回前与重提后的依据。
        int nextRevision = applicationSnapshotRepository.findMaxRevision(applicationId) + 1;
        Instant now = clockProvider.now();
        ApplicationSnapshot snapshot = proposalAssembler.snapshot(applicationId, proposal, nextRevision, now);
        applicationSnapshotRepository.insert(snapshot);

        ComputeApplication saved = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请流转后读取失败"));
        // 附带审批记录：退回原因已在库内，随同一次响应返回便于核对退回记录未被重提覆盖。
        return ApplicationDetail.from(saved, snapshot,
                applicationApprovalRecordRepository.findByApplicationId(applicationId));
    }
}
