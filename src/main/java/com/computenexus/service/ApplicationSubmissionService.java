package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.ComputeApplicationStatus;
import com.computenexus.domain.Offer;
import com.computenexus.domain.Project;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.domain.TeamBudget;
import com.computenexus.dto.ApplicationDetail;
import com.computenexus.dto.ApplicationSubmissionRequest;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.ComputeApplicationRepository;
import com.computenexus.mapper.ProjectRepository;
import com.computenexus.mapper.TeamBudgetRepository;
import com.computenexus.mapper.TeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 算力申请提交：以当前登录账号为申请人，为所属团队项目保存待审批申请与首版方案和报价快照。
 *
 * <p>校验链（任一步失败即整体不写入）：团队存在；调用者是所属团队负责人或有效成员；
 * 项目存在且归属路径上的团队；团队已配置预算；方案存在且最新报价有效；报价币种与
 * 团队固定币种一致；编号、申请金额与租用时长合法。
 *
 * <p>金额与币种口径（开工前已与需求方确认）：申请金额币种取团队预算固定币种；
 * 报价币种与团队币种不一致时拒绝提交（{@code CURRENCY_MISMATCH}）；团队未配置预算时
 * 拒绝提交（{@code BUDGET_NOT_FOUND}）。提交本身不占用预算，占用发生在批准（规格 2.1）。
 *
 * <p>估算结果与快照同源：复用 {@link CostEstimateService} 的公开计算口径，从提交时读取的
 * 同一份方案与报价数据生成预计总费用或已知费用与待确认项，随快照落库（ADR 0018）。
 * 报价待核验或已过期时返回 {@code QUOTE_UPDATE_REQUIRED}。
 */
@Service
public class ApplicationSubmissionService {

    private static final String TEAM_NOT_FOUND_MESSAGE = "团队不存在";

    private static final String TEAM_SCOPE_REQUIRED_MESSAGE = "需要所属团队的负责人或有效成员权限";

    private static final String PROJECT_NOT_FOUND_MESSAGE = "项目不存在或不属于该团队";

    private static final String BUDGET_NOT_FOUND_MESSAGE = "团队尚未配置预算";

    private static final String QUOTE_UPDATE_REQUIRED_MESSAGE = "报价待核验或已过期，请更新报价后重新提交";

    private static final String CURRENCY_MISMATCH_MESSAGE = "报价币种与团队预算币种不一致";

    private static final String TEAM_ID_MESSAGE = "团队编号必须是正整数";

    private static final String PROJECT_ID_MESSAGE = "项目编号必须是正整数";

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String AMOUNT_MESSAGE = "申请金额必须是大于 0 且最多两位小数的数值";

    private static final String DURATION_MESSAGE = "租用时长必须是大于 0 的数值";

    /** 金额允许的小数位数，沿用规格复核清单的金额口径；按数值判断，尾随零不占位数。 */
    private static final int MONEY_SCALE = 2;

    /** 初次提交的修订序号从 1 开始。 */
    private static final int FIRST_REVISION = 1;

    private final TeamRepository teamRepository;

    private final PermissionService permissionService;

    private final ProjectRepository projectRepository;

    private final TeamBudgetRepository teamBudgetRepository;

    private final OfferQueryService offerQueryService;

    private final CostEstimateService costEstimateService;

    private final ComputeApplicationRepository computeApplicationRepository;

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final ClockProvider clockProvider;

    public ApplicationSubmissionService(TeamRepository teamRepository,
                                        PermissionService permissionService,
                                        ProjectRepository projectRepository,
                                        TeamBudgetRepository teamBudgetRepository,
                                        OfferQueryService offerQueryService,
                                        CostEstimateService costEstimateService,
                                        ComputeApplicationRepository computeApplicationRepository,
                                        ApplicationSnapshotRepository applicationSnapshotRepository,
                                        ClockProvider clockProvider) {
        this.teamRepository = teamRepository;
        this.permissionService = permissionService;
        this.projectRepository = projectRepository;
        this.teamBudgetRepository = teamBudgetRepository;
        this.offerQueryService = offerQueryService;
        this.costEstimateService = costEstimateService;
        this.computeApplicationRepository = computeApplicationRepository;
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 提交算力申请：同一事务写入待审批申请与首版快照，返回含快照的申请详情。
     *
     * @param teamIdRaw 路径中的团队编号，必须是正整数
     * @param request   项目、方案、租用时长与申请金额
     * @param accountId 当前登录账号编号，作为申请人；不能由请求指定
     * @throws BizException 编号或金额非法返回 {@link ErrorCode#APPLICATION_INVALID_INPUT}；
     *                      团队不存在返回 {@link ErrorCode#TEAM_NOT_FOUND}；
     *                      没有所属团队身份返回 {@link ErrorCode#APPLICATION_FORBIDDEN}；
     *                      项目不存在或不属于该团队返回 {@link ErrorCode#PROJECT_NOT_FOUND}；
     *                      团队未配置预算返回 {@link ErrorCode#BUDGET_NOT_FOUND}；
     *                      方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      报价待核验或已过期返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}；
     *                      报价币种与团队币种不一致返回 {@link ErrorCode#CURRENCY_MISMATCH}
     */
    @Transactional
    public ApplicationDetail submit(String teamIdRaw, ApplicationSubmissionRequest request, long accountId) {
        long teamId = parsePositive(teamIdRaw, TEAM_ID_MESSAGE);
        long projectId = parsePositive(request == null ? null : request.getProjectId(), PROJECT_ID_MESSAGE);
        long offerId = parsePositive(request == null ? null : request.getOfferId(), OFFER_ID_MESSAGE);
        BigDecimal requestedAmount = parseAmount(request == null ? null : request.getRequestedAmount());
        BigDecimal rentalDurationHours = parseDuration(request == null ? null : request.getRentalDurationHours());

        if (teamRepository.findById(teamId).isEmpty()) {
            throw new BizException(ErrorCode.TEAM_NOT_FOUND, TEAM_NOT_FOUND_MESSAGE);
        }
        // 规格第 1 节：普通成员或团队负责人都可以发起本人申请；无团队身份一律拒绝。
        if (!permissionService.isTeamOwner(teamId, accountId)
                && !permissionService.isActiveMember(teamId, accountId)) {
            throw new BizException(ErrorCode.APPLICATION_FORBIDDEN, TEAM_SCOPE_REQUIRED_MESSAGE);
        }

        Project project = projectRepository.findById(projectId).orElse(null);
        if (project == null || project.getTeamId() == null || project.getTeamId() != teamId) {
            throw new BizException(ErrorCode.PROJECT_NOT_FOUND, PROJECT_NOT_FOUND_MESSAGE);
        }

        // 申请金额的币种来源是团队预算固定币种：未配置预算时无法确定币种，拒绝提交。
        TeamBudget teamBudget = teamBudgetRepository.findByTeamId(teamId).orElse(null);
        if (teamBudget == null) {
            throw new BizException(ErrorCode.BUDGET_NOT_FOUND, BUDGET_NOT_FOUND_MESSAGE);
        }

        Offer offer = offerQueryService.getPublicOffer(Long.toString(offerId));
        ReferenceQuote quote = offer.getLatestQuote();
        QuoteStatus quoteStatus = offerQueryService.quoteStatus(quote);
        if (quote == null || quoteStatus != QuoteStatus.VALID) {
            throw new BizException(ErrorCode.QUOTE_UPDATE_REQUIRED, QUOTE_UPDATE_REQUIRED_MESSAGE);
        }
        if (!teamBudget.getCurrency().equals(quote.getCurrency())) {
            throw new BizException(ErrorCode.CURRENCY_MISMATCH, CURRENCY_MISMATCH_MESSAGE);
        }

        // 估算与快照同源：把本次已读取的方案与报价交给费用估算的同一口径，
        // 不做二次读取，避免两次读取之间报价更新导致快照与估算取自不同版本。
        CostEstimateRequest estimateRequest = new CostEstimateRequest();
        estimateRequest.setDurationHours(rentalDurationHours);
        CostEstimateResponse estimate = costEstimateService.estimate(offer, estimateRequest);

        Instant now = clockProvider.now();
        ComputeApplication application = new ComputeApplication();
        application.setTeamId(teamId);
        application.setProjectId(projectId);
        application.setApplicantAccountId(accountId);
        application.setHandlerAccountId(accountId);
        application.setOfferId(offerId);
        application.setRequestedAmount(requestedAmount);
        application.setCurrency(teamBudget.getCurrency());
        application.setRentalDurationHours(rentalDurationHours);
        application.setStatus(ComputeApplicationStatus.PENDING_APPROVAL);
        application.setRecordedAt(now);
        long applicationId = computeApplicationRepository.insert(application);
        application.setId(applicationId);

        ApplicationSnapshot snapshot = buildSnapshot(applicationId, offer, quote, requestedAmount,
                rentalDurationHours, estimate, now);
        applicationSnapshotRepository.insert(snapshot);

        // 回读带展示列（项目名称、申请人用户名）的记录，使提交响应与详情接口同源。
        ComputeApplication saved = computeApplicationRepository.findById(applicationId)
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL_ERROR, "申请写入后读取失败"));
        return ApplicationDetail.from(saved, snapshot);
    }

    /**
     * 按提交当时的方案与报价值组装首版快照；配置文本、计费明细与核验时间此后不再变化。
     */
    private ApplicationSnapshot buildSnapshot(long applicationId, Offer offer, ReferenceQuote quote,
                                              BigDecimal requestedAmount, BigDecimal rentalDurationHours,
                                              CostEstimateResponse estimate, Instant now) {
        ApplicationSnapshot snapshot = new ApplicationSnapshot();
        snapshot.setApplicationId(applicationId);
        snapshot.setOfferId(offer.getId());
        snapshot.setPlatformName(offer.getPlatformName());
        snapshot.setGpuModelName(offer.getGpuModelName());
        snapshot.setGpuCount(offer.getGpuCount());
        snapshot.setConfiguration(offer.getConfiguration());
        snapshot.setRentalDurationHours(rentalDurationHours);
        snapshot.setCurrency(quote.getCurrency());
        snapshot.setBillingMode(quote.getBillingMode());
        snapshot.setUnitPrice(quote.getUnitPrice());
        snapshot.setFixedFee(quote.getFixedFee());
        snapshot.setBillingQuantity(quote.getBillingQuantity());
        snapshot.setMandatoryFee(quote.getMandatoryFee());
        snapshot.setSourceUrl(quote.getSourceUrl());
        snapshot.setVerifiedAt(quote.getVerifiedAt());
        snapshot.setRequestedAmount(requestedAmount);
        snapshot.setRevision(FIRST_REVISION);
        snapshot.setEstimatedTotalCost(estimate.estimatedTotalCost());
        snapshot.setKnownCost(estimate.knownCost());
        snapshot.setPendingItems(ApplicationSnapshot.pendingItemsText(estimate.pendingItems()));
        snapshot.setRecordedAt(now);
        return snapshot;
    }

    private long parsePositive(String raw, String message) {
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

    private BigDecimal parseAmount(String raw) {
        BigDecimal amount = parseDecimal(raw, AMOUNT_MESSAGE);
        if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw invalidInput(AMOUNT_MESSAGE);
        }
        return amount;
    }

    private BigDecimal parseDuration(String raw) {
        BigDecimal duration = parseDecimal(raw, DURATION_MESSAGE);
        if (duration.signum() <= 0) {
            throw invalidInput(DURATION_MESSAGE);
        }
        return duration;
    }

    private BigDecimal parseDecimal(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(message);
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.APPLICATION_INVALID_INPUT, message);
    }
}
