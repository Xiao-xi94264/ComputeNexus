package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.QuoteStatus;
import com.computenexus.domain.ReferenceQuote;
import com.computenexus.dto.OfferDetail;
import com.computenexus.dto.OfferListItem;
import com.computenexus.dto.OfferQuoteView;
import com.computenexus.dto.PageResponse;
import com.computenexus.mapper.OfferRepository;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 公开方案查询。两个入口都不需要登录，也不判断调用者身份。
 *
 * <p>入参校验集中在服务层：分页与筛选参数一律按字符串接收再自行解析，
 * 使非法输入返回 {@link ErrorCode#INVALID_INPUT} 的统一返回体，而不是容器默认的错误页。
 *
 * <p>报价状态不落库，由 {@link ClockProvider} 的当前时间与库内到期时间判定：
 * 当前时间早于到期时间为有效报价，到达或超过到期时间即为历史报价。
 */
@Service
public class OfferQueryService {

    /** 默认页码。 */
    private static final int DEFAULT_PAGE = 1;

    /** 默认单页条数。 */
    private static final int DEFAULT_PAGE_SIZE = 20;

    /** 单页最多条数。 */
    private static final int MAX_PAGE_SIZE = 100;

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private final OfferRepository offerRepository;

    private final ClockProvider clockProvider;

    public OfferQueryService(OfferRepository offerRepository, ClockProvider clockProvider) {
        this.offerRepository = offerRepository;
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
        int requestedPage = parsePage(page);
        int requestedPageSize = parsePageSize(pageSize);
        String modelFilter = blankToNull(gpuModel);
        Integer countFilter = parseGpuCount(gpuCount);

        long totalItems = offerRepository.countPublicOffers(modelFilter, countFilter);
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + requestedPageSize - 1) / requestedPageSize);

        // 页码可能很大，偏移量用 long 计算，避免乘法溢出成负数而落到第一页。
        long offset = (long) (requestedPage - 1) * requestedPageSize;
        List<OfferListItem> items = offerRepository
                .findPublicOffers(modelFilter, countFilter, requestedPageSize, offset)
                .stream()
                .map(this::toListItem)
                .toList();
        return new PageResponse<>(items, requestedPage, requestedPageSize, totalItems, totalPages);
    }

    /**
     * 公开方案详情：配置、来源链接、最新可展示报价与入口状态。
     *
     * @param offerId 方案编号，必须为正整数
     * @throws BizException 编号非法返回 {@link ErrorCode#INVALID_INPUT}，方案不存在返回
     *                      {@link ErrorCode#OFFER_NOT_FOUND}
     */
    public OfferDetail getOfferDetail(String offerId) {
        long id = parseOfferId(offerId);
        Offer offer = offerRepository.findOffer(id)
                .orElseThrow(() -> new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE));
        return new OfferDetail(offer.getId(), offer.getPlatformName(), offer.getGpuModelName(),
                offer.getGpuCount(), offer.getConfiguration(), offer.getSourceUrl(), offer.getEntryStatus(),
                publicRentalEntryUrl(offer), toQuoteView(offer.getLatestQuote()));
    }

    private OfferListItem toListItem(Offer offer) {
        ReferenceQuote quote = offer.getLatestQuote();
        return new OfferListItem(offer.getId(), offer.getPlatformName(), offer.getGpuModelName(),
                offer.getGpuCount(), offer.getConfiguration(), offer.getSourceUrl(), offer.getEntryStatus(),
                quoteStatus(quote), quote == null ? null : quote.getVerifiedAt());
    }

    private OfferQuoteView toQuoteView(ReferenceQuote quote) {
        if (quote == null) {
            return new OfferQuoteView(QuoteStatus.PENDING_VERIFICATION, null, null, null, null, null,
                    null, null, null, null);
        }
        return new OfferQuoteView(quoteStatus(quote), quote.getVerifiedAt(), quote.getExpiresAt(),
                quote.getSourceUrl(), quote.getCurrency(), quote.getBillingMode(), quote.getUnitPrice(),
                quote.getFixedFee(), quote.getBillingQuantity(), quote.getMandatoryFee());
    }

    /**
     * 报价展示状态：没有成功核验的报价为待核验；当前时间达到到期时间即进入历史报价。
     */
    private QuoteStatus quoteStatus(ReferenceQuote quote) {
        if (quote == null) {
            return QuoteStatus.PENDING_VERIFICATION;
        }
        return clockProvider.now().isBefore(quote.getExpiresAt()) ? QuoteStatus.VALID : QuoteStatus.HISTORICAL;
    }

    /**
     * 仅入口已确认可用时公开地址；尚未确认可用与已确认失效都只返回状态。
     */
    private String publicRentalEntryUrl(Offer offer) {
        if (offer.getEntryStatus() != OfferEntryStatus.CONFIRMED_AVAILABLE) {
            return null;
        }
        return offer.getRentalEntryUrl();
    }

    private int parsePage(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PAGE;
        }
        int value = parseInt(raw, "页码必须是大于 0 的整数");
        if (value < 1) {
            throw invalidInput("页码必须从 1 开始");
        }
        return value;
    }

    private int parsePageSize(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PAGE_SIZE;
        }
        int value = parseInt(raw, "分页大小必须是大于 0 的整数");
        if (value < 1) {
            throw invalidInput("分页大小必须大于 0");
        }
        if (value > MAX_PAGE_SIZE) {
            throw invalidInput("分页大小不能超过 " + MAX_PAGE_SIZE);
        }
        return value;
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

    private long parseOfferId(String raw) {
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
