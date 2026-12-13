package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Account;
import com.computenexus.domain.ApplicationApprovalRecord;
import com.computenexus.domain.ApplicationDecisionAction;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.TeamMembership;
import com.computenexus.domain.TeamMembershipStatus;
import com.computenexus.dto.TeamMembershipResponse;
import com.computenexus.mapper.AccountRepository;
import com.computenexus.mapper.ApplicationApprovalRecordRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.TeamMembershipRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 团队成员移除：所属团队负责人把普通成员的有效关系置为已移除，并在同一事务内处理该成员的在途申请。
 *
 * <p>权限入口不在这里重复实现：调用方必须先经过
 * {@link TeamMembershipAccessService#requireMemberManagementOwner}。本服务只校验目标关系：
 * <ul>
 *   <li>关系不存在或不属于路径上的团队：404 {@code MEMBERSHIP_NOT_FOUND}，不区分两种情形；</li>
 *   <li>关系属于负责人本人：409 {@code INVALID_TRANSITION}，负责人不是普通成员
 *       （规格第 1 节把管理范围限定为普通成员）；</li>
 *   <li>关系已是失效状态或已被并发移除：409 {@code INVALID_TRANSITION}，保持原状态。</li>
 * </ul>
 *
 * <p>在途申请按 ADR 0004 与规格 2.1 处理，且不触碰预算、费用与快照：
 * <ul>
 *   <li>待审批、待修改：按 7-7 的未批准取消规则流转为已取消，复用同一条状态谓词与
 *       {@code approval_record} 的 {@code CANCEL} 记录（办理人为本次执行移除的负责人，
 *       负责人自审恒为否），原报价快照与提交历史保留，原先没有占用，不释放额度；</li>
 *   <li>已批准、待费用确认：只把经办人改为所属团队负责人，原申请人保留，
 *       状态、批准金额、两级占用与费用登记保持原值；</li>
 *   <li>已拒绝、已取消、已结算：终态历史保持原样。</li>
 * </ul>
 *
 * <p>并发：成员关系与每笔申请的流转都用「当前状态等于期望值」的条件更新，影响 0 行时
 * 重新读取该申请的实际状态再分派；状态在有限次内仍反复变化则整体回滚，不留下半处理的离队结果。
 */
@Service
public class MemberRemovalService {

    private static final String MEMBERSHIP_ID_MESSAGE = "成员关系编号必须是正整数";

    private static final String MEMBERSHIP_NOT_FOUND_MESSAGE = "成员关系不存在或不属于该团队";

    private static final String OWNER_MEMBERSHIP_MESSAGE = "负责人不能移除本人的成员关系";

    private static final String INACTIVE_MEMBERSHIP_MESSAGE = "该成员关系不是有效成员，不能移除";

    private static final String APPLICATION_MISSING_MESSAGE = "在途申请读取失败";

    private static final String APPLICATION_UNSTABLE_MESSAGE = "在途申请状态持续变化，未能完成离队处理";

    /** 系统触发取消的原因：随审批记录保存，供原申请人回查。 */
    private static final String REMOVAL_CANCEL_REASON = "负责人移除成员，未批准申请自动取消";

    /** 状态在并发中被反复改变时最多重试的次数：超过即整体回滚，不写入半处理结果。 */
    private static final int MAX_STATE_ATTEMPTS = 3;

    private final TeamMembershipRepository teamMembershipRepository;

    private final AccountRepository accountRepository;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationApprovalRecordRepository applicationApprovalRecordRepository;

    private final ClockProvider clockProvider;

    public MemberRemovalService(TeamMembershipRepository teamMembershipRepository,
                                AccountRepository accountRepository,
                                ComputeApplicationRepository computeApplicationRepository,
                                ApplicationApprovalRecordRepository applicationApprovalRecordRepository,
                                ClockProvider clockProvider) {
        this.teamMembershipRepository = teamMembershipRepository;
        this.accountRepository = accountRepository;
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationApprovalRecordRepository = applicationApprovalRecordRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 移除一名普通成员，并处理其在所属团队的全部在途算力申请。
     *
     * @param teamId            路径上的团队编号，调用方已确认当前账号是该团队负责人
     * @param membershipIdRaw   路径上的成员关系编号；非法与不可见同按 404 处理
     * @param operatorAccountId 执行移除的负责人账号编号，不能由请求指定
     * @return 已移除的成员关系
     * @throws BizException 关系不存在或不属于该团队返回 {@link ErrorCode#MEMBERSHIP_NOT_FOUND}；
     *                      关系属于负责人本人、已失效或已被并发移除返回
     *                      {@link ErrorCode#MEMBERSHIP_INVALID_TRANSITION}
     */
    @Transactional
    public TeamMembershipResponse removeMember(Long teamId, String membershipIdRaw, long operatorAccountId) {
        long membershipId = parseMembershipId(membershipIdRaw);

        TeamMembership membership = teamMembershipRepository.findById(membershipId)
                .filter(candidate -> teamId.equals(candidate.getTeamId()))
                .orElseThrow(() -> new BizException(ErrorCode.MEMBERSHIP_NOT_FOUND, MEMBERSHIP_NOT_FOUND_MESSAGE));

        if (membership.getAccountId() != null && membership.getAccountId() == operatorAccountId) {
            throw new BizException(ErrorCode.MEMBERSHIP_INVALID_TRANSITION, OWNER_MEMBERSHIP_MESSAGE);
        }
        if (!membership.isActive()) {
            throw new BizException(ErrorCode.MEMBERSHIP_INVALID_TRANSITION, INACTIVE_MEMBERSHIP_MESSAGE);
        }

        // 条件更新拦住重复移除与并发移除：0 行时整个事务回滚，申请与记录不做任何改动。
        int updated = teamMembershipRepository.updateStatusIfCurrent(membershipId,
                TeamMembershipStatus.ACTIVE.name(), TeamMembershipStatus.REMOVED.name());
        if (updated == 0) {
            throw new BizException(ErrorCode.MEMBERSHIP_INVALID_TRANSITION, INACTIVE_MEMBERSHIP_MESSAGE);
        }
        membership.setStatus(TeamMembershipStatus.REMOVED);

        handleInFlightApplications(teamId, membership.getAccountId(), operatorAccountId);

        Account account = accountRepository.findById(membership.getAccountId())
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "成员账号读取失败"));
        return TeamMembershipResponse.from(membership, account.getUsername());
    }

    /**
     * 逐笔处理该成员在本团队的全部申请：取消未批准、交接已批准与待费用确认、保留终态历史。
     */
    private void handleInFlightApplications(long teamId, long applicantAccountId, long ownerAccountId) {
        List<ComputeApplication> applications =
                computeApplicationRepository.findByTeamIdAndApplicantAccountId(teamId, applicantAccountId);
        for (ComputeApplication application : applications) {
            handleOneInFlightApplication(application.getId(), applicantAccountId, ownerAccountId);
        }
    }

    /**
     * 按申请的实际状态分派一次处理；条件更新影响 0 行说明读取后状态被并发改变，
     * 重新读取后按新状态再分派，最多 {@value #MAX_STATE_ATTEMPTS} 次。
     */
    private void handleOneInFlightApplication(long applicationId, long applicantAccountId, long ownerAccountId) {
        for (int attempt = 0; attempt < MAX_STATE_ATTEMPTS; attempt++) {
            ComputeApplication current = computeApplicationRepository.findById(applicationId)
                    .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, APPLICATION_MISSING_MESSAGE));
            switch (current.getStatus()) {
                case PENDING_APPROVAL, PENDING_REVISION -> {
                    if (cancelUnapproved(applicationId, current.getStatus(), ownerAccountId)) {
                        return;
                    }
                }
                case APPROVED, PENDING_EXPENSE_CONFIRMATION -> {
                    if (computeApplicationRepository.updateHandlerForDeparture(applicationId,
                            applicantAccountId, ownerAccountId) > 0) {
                        return;
                    }
                }
                // 已拒绝、已取消与已结算为终态：离队处理保留历史，不做任何改写。
                case REJECTED, CANCELLED, SETTLED -> {
                    return;
                }
            }
        }
        throw new BizException(ErrorCode.INTERNAL_ERROR, APPLICATION_UNSTABLE_MESSAGE);
    }

    /**
     * 未批准申请按 7-7 规则终止：状态流转为已取消后写一条 {@code CANCEL} 记录，
     * 原因说明由移除触发；不写预算流水，也不改申请金额、方案与快照。
     *
     * @return 是否已由本次调用完成流转；false 表示状态被并发改变，需重新判定
     */
    private boolean cancelUnapproved(long applicationId, ComputeApplicationStatus expectedStatus,
                                     long ownerAccountId) {
        if (computeApplicationRepository.updateStatusIfCurrent(applicationId, expectedStatus,
                ComputeApplicationStatus.CANCELLED) == 0) {
            return false;
        }
        Instant now = clockProvider.now();
        ApplicationApprovalRecord record = new ApplicationApprovalRecord();
        record.setApplicationId(applicationId);
        record.setOperationNumber(UUID.randomUUID().toString());
        record.setAction(ApplicationDecisionAction.CANCEL);
        record.setApproverAccountId(ownerAccountId);
        // 取消不是负责人审批：自审只适用于负责人以审批身份处理本人申请。
        record.setOwnerSelfReview(false);
        record.setApprovedAmount(null);
        record.setReason(REMOVAL_CANCEL_REASON);
        record.setRecordedAt(now);
        record.setId(applicationApprovalRecordRepository.insert(record));
        return true;
    }

    private long parseMembershipId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.MEMBERSHIP_NOT_FOUND, MEMBERSHIP_NOT_FOUND_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.MEMBERSHIP_NOT_FOUND, MEMBERSHIP_NOT_FOUND_MESSAGE);
        }
        if (value < 1) {
            throw new BizException(ErrorCode.MEMBERSHIP_NOT_FOUND, MEMBERSHIP_NOT_FOUND_MESSAGE);
        }
        return value;
    }
}
