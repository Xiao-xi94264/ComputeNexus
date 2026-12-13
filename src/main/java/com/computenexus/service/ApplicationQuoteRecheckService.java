package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ApplicationSnapshot;
import com.computenexus.domain.ComputeApplication;
import com.computenexus.domain.Offer;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.CostEstimateRequest;
import com.computenexus.dto.CostEstimateResponse;
import com.computenexus.mapper.ApplicationSnapshotRepository;
import com.computenexus.mapper.ReferenceQuoteRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 批准前的报价核对：办理批准时，申请所依据的报价已到期、最新报价换了币种，或最新完整预计总费用
 * 超过申请金额时，返回更新报价和申请金额的提示，申请保持待审批（规格 2.1、第 6 节场景 3）。
 *
 * <p>到期判定用<b>原报价保存的到期时间</b>：按适用快照（未被变更引用或其变更已批准的最新一版）
 * 的方案编号与核验时间
 * 回到 {@code reference_quote} 取出当时那笔报价，复用 {@link OfferQueryService#quoteStatus} 的
 * 有效／历史口径与 {@link com.computenexus.common.ClockProvider} 的当前时间。不按当前的平台有效期
 * 从核验时间重算——平台有效期调整只用于随后登记的报价，旧报价的到期时间在登记时一次算定
 * （规格复核清单），按当前配置重算会把仍在有效期内的旧报价误判为到期，或把已到期的旧报价
 * 误判为有效。
 *
 * <p>最新预计总费用复用 {@link CostEstimateService} 的既有估算口径（3-1、3-2 票）：取该方案的
 * 最新报价，按快照保存的租用时长与卡数估算，费用数据不全时只返回已知费用与待确认项。只有完整
 * 估算出的预计总费用才与申请金额比较，费用数据不全时审批以申请金额和两项额度为准（规格 2.1）。
 * 币种不同则金额不可比，按报价已变化处理，不以换算后的数值参与比较。
 *
 * <p>本服务只读取，不写任何记录；调用方在预算读取与写入之前调用，因此拒绝时审批记录、
 * 预算占用与预算流水都不会新增。
 */
@Service
public class ApplicationQuoteRecheckService {

    private static final String SNAPSHOT_MISSING_MESSAGE = "申请没有方案和报价快照，无法核对报价，请更新报价和申请金额后重新提交";

    private static final String QUOTE_MISSING_MESSAGE = "申请所依据的原报价不存在，请更新报价和申请金额后重新提交";

    private static final String QUOTE_EXPIRED_MESSAGE = "原报价已到期，请更新报价和申请金额后重新提交";

    private static final String QUOTE_CURRENCY_MESSAGE = "最新报价的币种与申请币种不一致，请更新报价或申请金额";

    private static final String TOTAL_COST_EXCEEDED_MESSAGE = "最新预计总费用已超过申请金额，请更新报价或申请金额";

    private final ApplicationSnapshotRepository applicationSnapshotRepository;

    private final ReferenceQuoteRepository referenceQuoteRepository;

    private final OfferQueryService offerQueryService;

    private final CostEstimateService costEstimateService;

    public ApplicationQuoteRecheckService(ApplicationSnapshotRepository applicationSnapshotRepository,
                                          ReferenceQuoteRepository referenceQuoteRepository,
                                          OfferQueryService offerQueryService,
                                          CostEstimateService costEstimateService) {
        this.applicationSnapshotRepository = applicationSnapshotRepository;
        this.referenceQuoteRepository = referenceQuoteRepository;
        this.offerQueryService = offerQueryService;
        this.costEstimateService = costEstimateService;
    }

    /**
     * 校验申请可以按提交时的报价依据批准。
     *
     * <p>经提交、重提产生的申请一定有适用快照；没有快照的申请没有可核对的有效报价，
     * 审批按规格复核清单「审批采用可核验的有效报价」拒绝，要求先更新报价。
     *
     * @param application 待审批的算力申请，其申请金额为将要批准的金额
     * @throws BizException 没有快照、原报价记录缺失、原报价已到期、最新报价币种与申请币种不一致，
     *                      或最新完整预计总费用超过申请金额时返回 {@link ErrorCode#QUOTE_UPDATE_REQUIRED}
     */
    public void requireQuoteUpToDate(ComputeApplication application) {
        ApplicationSnapshot snapshot = applicationSnapshotRepository.findApplicableByApplicationId(application.getId())
                .orElseThrow(() -> quoteUpdateRequired(SNAPSHOT_MISSING_MESSAGE));

        // 原报价按「方案 + 核验时间」定位：同一方案同一核验时间只有一份报价（规格第 3 节）。
        ReferenceQuote originalQuote = referenceQuoteRepository
                .findByOfferIdAndVerifiedAt(snapshot.getOfferId(), snapshot.getVerifiedAt())
                .orElseThrow(() -> quoteUpdateRequired(QUOTE_MISSING_MESSAGE));
        if (offerQueryService.quoteStatus(originalQuote) != QuoteStatus.VALID) {
            throw quoteUpdateRequired(QUOTE_EXPIRED_MESSAGE);
        }

        Offer offer = offerQueryService.getPublicOffer(Long.toString(snapshot.getOfferId()));
        ReferenceQuote latestQuote = offer.getLatestQuote();
        if (latestQuote == null || !application.getCurrency().equals(latestQuote.getCurrency())) {
            throw quoteUpdateRequired(QUOTE_CURRENCY_MESSAGE);
        }

        CostEstimateRequest estimateRequest = new CostEstimateRequest();
        estimateRequest.setDurationHours(snapshot.getRentalDurationHours());
        // 按卡计费时用量取快照保存的卡数：方案卡数在提交后可能被改写，报价比较必须针对申请人
        // 当时的配置（规格第 3 节快照「卡数」、ADR 0018）。按整机计费仍按 1 台估算。
        if (CostEstimateService.BILLING_MODE_PER_GPU.equals(latestQuote.getBillingMode())) {
            estimateRequest.setQuantity(BigDecimal.valueOf(snapshot.getGpuCount()));
        }
        CostEstimateResponse estimate = costEstimateService.estimate(offer, estimateRequest);

        BigDecimal latestTotalCost = estimate.estimatedTotalCost();
        if (latestTotalCost != null && latestTotalCost.compareTo(application.getRequestedAmount()) > 0) {
            throw quoteUpdateRequired(TOTAL_COST_EXCEEDED_MESSAGE);
        }
    }

    private BizException quoteUpdateRequired(String message) {
        return new BizException(ErrorCode.QUOTE_UPDATE_REQUIRED, message);
    }
}
