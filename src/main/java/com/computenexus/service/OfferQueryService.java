package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.DomesticCurrency;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.OfferDetail;
import com.computenexus.dto.OfferListItem;
import com.computenexus.dto.OfferQuoteView;
import com.computenexus.dto.PageQuery;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.OfferRepository;
import com.computenexus.mapper.ReferenceQuoteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 公开方案查询，无需登录。
 *
 * <p>入参校验集中在服务层：分页与筛选参数一律按字符串接收再自行解析，
 * 使非法输入返回 {@link ErrorCode#INVALID_INPUT} 的统一返回体，而不是容器默认的错误页。
 *
 * <p>报价状态不落库，由 {@link ClockProvider} 的当前时间与库内到期时间判定：
 * 当前时间早于到期时间为有效报价，到达或超过到期时间即为历史报价。
 */
@Service
public class OfferQueryService {

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String ENTRY_UNAVAILABLE_MESSAGE = "官方租赁入口暂不可用";

    private final OfferRepository offerRepository;

    private final ReferenceQuoteRepository referenceQuoteRepository;

    private final ClockProvider clockProvider;

    public OfferQueryService(OfferRepository offerRepository, ReferenceQuoteRepository referenceQuoteRepository,
                             ClockProvider clockProvider) {
        this.offerRepository = offerRepository;
        this.referenceQuoteRepository = referenceQuoteRepository;
        this.clockProvider = clockProvider;
    }

    /**
     * 公开方案列表：支持 GPU 型号、卡数筛选与分页。
     *
     * @param gpuModel 可选，GPU 型号名称；空白视为不筛选
     * @param gpuCount 可选，卡数；必须是大于 0 的整数
     * @param page     可选，页码，从 1 开始
     * @param pageSize 可选，单页条数，1 到 100
     */
    public PageResponse<OfferListItem> listPublicOffers(String gpuModel, String gpuCount, String page,
                                                        String pageSize) {
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        String modelFilter = blankToNull(gpuModel);
        Integer countFilter = parseGpuCount(gpuCount);

        long totalItems = offerRepository.countPublicOffers(modelFilter, countFilter);
        Instant now = clockProvider.now();
        List<OfferListItem> items = offerRepository
                .findPublicOffers(modelFilter, countFilter, pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(offer -> toListItem(offer, now))
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    /**
     * 按字符串编号读取单个公开方案及其最新报价，供同一公开读路径的其他入口复用。
     *
     * @param offerId 方案编号，必须为正整数
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}，方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}
     */
    public Offer getPublicOffer(String offerId) {
        long id = parseOfferId(offerId);
        return offerRepository.findPublicOffer(id)
                .orElseThrow(this::offerNotFound);
    }

    public Offer getStoredOffer(long id) {
        return offerRepository.findOffer(id).orElseThrow(this::offerNotFound);
    }

    /**
     * 公开方案详情：配置、来源链接、最新可展示报价与入口状态。
     *
     * @param offerId 方案编号，必须为正整数
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}，方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}
     */
    public OfferDetail getOfferDetail(String offerId) {
        Offer offer = getPublicOffer(offerId);
        return new OfferDetail(offer.getId(), offer.getPlatformName(), offer.getGpuModelName(),
                offer.getGpuCount(), offer.getConfiguration(), offer.getSourceUrl(), offer.getEntryStatus(),
                publicRentalEntryUrl(offer), toQuoteView(offer.getLatestQuote(), clockProvider.now()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<OfferQuoteView> listOfferQuotes(String offerId, String page, String pageSize) {
        PageQuery pageQuery = PageQuery.of(page, pageSize);
        long id = getPublicOffer(offerId).getId();
        return quoteHistory(id, pageQuery, DomesticCurrency.CNY);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<OfferQuoteView> listStoredOfferQuotes(String offerId, String page, String pageSize) {
        long id = parseOfferId(offerId);
        if (!offerRepository.existsById(id)) {
            throw offerNotFound();
        }

        return quoteHistory(id, PageQuery.of(page, pageSize), null);
    }

    private PageResponse<OfferQuoteView> quoteHistory(long id, PageQuery pageQuery, String currency) {
        long totalItems = referenceQuoteRepository.countByOfferId(id, currency);
        Instant now = clockProvider.now();
        List<OfferQuoteView> items = referenceQuoteRepository
                .findByOfferId(id, currency, pageQuery.pageSize(), pageQuery.offset())
                .stream()
                .map(quote -> toQuoteView(quote, now))
                .toList();
        return new PageResponse<>(items, pageQuery.page(), pageQuery.pageSize(), totalItems,
                pageQuery.totalPages(totalItems));
    }

    private BizException offerNotFound() {
        return new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE);
    }

    /**
     * 解析公开官方租赁跳转：返回已确认可用入口保存的第三方地址。
     *
     * <p>入口状态与报价状态分别判断（规格 2.3）：报价成为历史报价不影响跳转，
     * 只有入口本身尚未确认可用或已确认失效时按规格 2.4 返回入口暂不可用。
     * 本方法只读，不写入任何记录；方案、入口状态与报价记录保持原值。
     *
     * @param offerId 方案编号，必须为正整数
     * @return 第三方平台官方租赁入口地址
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}，方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}，入口不是已确认可用返回
     *                      {@link ErrorCode#ENTRY_UNAVAILABLE}
     */
    @Transactional(readOnly = true)
    public String resolveRentalEntryUrl(String offerId) {
        Offer offer = getPublicOffer(offerId);
        if (offer.getEntryStatus() != OfferEntryStatus.CONFIRMED_AVAILABLE) {
            throw new BizException(ErrorCode.ENTRY_UNAVAILABLE, ENTRY_UNAVAILABLE_MESSAGE);
        }
        // 入口状态维护保证已确认可用必有地址；此处为防御库内历史脏数据，不再发起跳转。
        if (offer.getRentalEntryUrl() == null || offer.getRentalEntryUrl().isBlank()) {
            throw new BizException(ErrorCode.ENTRY_UNAVAILABLE, ENTRY_UNAVAILABLE_MESSAGE);
        }
        return offer.getRentalEntryUrl();
    }

    private OfferListItem toListItem(Offer offer, Instant now) {
        ReferenceQuote quote = offer.getLatestQuote();
        return new OfferListItem(offer.getId(), offer.getPlatformName(), offer.getGpuModelName(),
                offer.getGpuCount(), offer.getConfiguration(), offer.getSourceUrl(), offer.getEntryStatus(),
                quoteStatus(quote, now), quote == null ? null : quote.getVerifiedAt());
    }

    private OfferQuoteView toQuoteView(ReferenceQuote quote, Instant now) {
        if (quote == null) {
            return new OfferQuoteView(QuoteStatus.PENDING_VERIFICATION, null, null, null, null, null,
                    null, null, null, null);
        }
        return new OfferQuoteView(quoteStatus(quote, now), quote.getVerifiedAt(), quote.getExpiresAt(),
                quote.getSourceUrl(), quote.getCurrency(), quote.getBillingMode(), quote.getUnitPrice(),
                quote.getFixedFee(), quote.getBillingQuantity(), quote.getMandatoryFee());
    }

    /**
     * 报价展示状态：没有成功核验的报价为待核验；当前时间达到到期时间即进入历史报价。
     * 公开，供同一公开读路径的其他入口共用同一状态判定口径。
     */
    public QuoteStatus quoteStatus(ReferenceQuote quote) {
        return quoteStatus(quote, clockProvider.now());
    }

    private QuoteStatus quoteStatus(ReferenceQuote quote, Instant now) {
        if (quote == null) {
            return QuoteStatus.PENDING_VERIFICATION;
        }
        return now.isBefore(quote.getExpiresAt()) ? QuoteStatus.VALID : QuoteStatus.HISTORICAL;
    }

    /**
     * 仅入口已确认可用时公开地址；尚未确认可用与已确认失效都只返回状态。
     * 公开，供同一公开读路径的其他入口（如方案对比、推荐结果回查）共用同一可见性口径。
     */
    public String publicRentalEntryUrl(Offer offer) {
        return publicRentalEntryUrl(offer.getEntryStatus(), offer.getRentalEntryUrl());
    }

    /**
     * 入口可见性口径的单一实现：只有已确认可用时返回地址，其余状态返回 {@code null}。
     */
    public String publicRentalEntryUrl(OfferEntryStatus entryStatus, String rentalEntryUrl) {
        if (entryStatus != OfferEntryStatus.CONFIRMED_AVAILABLE) {
            return null;
        }
        return rentalEntryUrl;
    }

    private Integer parseGpuCount(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        int value = parseInt(raw, "卡数必须是大于 0 的整数");
        if (value < 1) {
            throw invalidInput("卡数必须大于 0");
        }
        return value;
    }

    /**
     * 解析方案编号字符串：必须是正整数，非法输入返回 {@link ErrorCode#INVALID_INPUT}。
     * 公开，供同一公开读路径的其他入口（如方案对比去重）共用同一校验口径。
     */
    public long parseOfferId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        if (value < 1) {
            throw invalidInput(OFFER_ID_MESSAGE);
        }
        return value;
    }

    private int parseInt(String raw, String message) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
    }

    private String blankToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
