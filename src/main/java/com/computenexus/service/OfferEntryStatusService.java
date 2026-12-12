package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.SourceLinkValidator;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.dto.OfferEntryStatusRequest;
import com.computenexus.dto.OfferEntryStatusResponse;
import com.computenexus.mapper.OfferConfigurationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 官方租赁入口维护：管理员单独核对入口状态，只改入口状态与入口地址。
 *
 * <p>校验顺序与 06 票一致：编号格式 → 请求体（状态、来源链接、入口地址）→ 记录存在性 → 写入。
 * 入参问题先于数据库访问报出；校验失败时不会触碰原记录，也不会改动任何报价行。
 *
 * <p>状态判定（规格 2.3、第 4 节）：
 * <ul>
 *   <li>已确认可用的入口更换了地址：按第 4 节回到尚未确认可用，等管理员核对新地址；这是唯一
 *       由回落取代请求状态的情形。</li>
 *   <li>其余情形按请求状态流转，只有 {@link OfferEntryStatus#canTransitionTo(OfferEntryStatus)}
 *       允许的四条流转可写入，其余（含同状态重复提交）一律
 *       {@link ErrorCode#INVALID_TRANSITION}，原状态保留。</li>
 * </ul>
 *
 * <p>确认可用必须落到一条地址上：状态写入已确认可用而库内与请求都没有入口地址时，没有可打开的
 * 入口，按 {@link ErrorCode#INVALID_SOURCE} 拒绝。核实失效只是关闭入口，不要求地址（规格 2.3）。
 */
@Service
public class OfferEntryStatusService {

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    private static final String ENTRY_STATUS_MESSAGE = "入口状态必须是 UNCONFIRMED、CONFIRMED_AVAILABLE 或 CONFIRMED_INVALID";

    private static final String ENTRY_URL_MESSAGE = "官方租赁入口不能为空";

    private static final String INVALID_TRANSITION_MESSAGE = "入口状态不允许从当前状态流转到请求的状态";

    private final OfferConfigurationRepository offerConfigurationRepository;

    public OfferEntryStatusService(OfferConfigurationRepository offerConfigurationRepository) {
        this.offerConfigurationRepository = offerConfigurationRepository;
    }

    /**
     * 按编号核对官方租赁入口。
     *
     * @throws BizException 编号非法、请求体为空或入口状态取值非法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源链接不合规、入口地址不合规或核对时没有入口地址返回
     *                      {@link ErrorCode#INVALID_SOURCE}；
     *                      方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      流转不在规格允许列表内返回 {@link ErrorCode#INVALID_TRANSITION}
     */
    @Transactional
    public OfferEntryStatusResponse update(String rawOfferId, OfferEntryStatusRequest request) {
        long offerId = parseOfferId(rawOfferId);
        // 校验在读取与写入之前完成：入参不合规时原记录不会被碰到。
        OfferEntryStatus requested = requireEntryStatus(request);
        // 来源链接是本次核对所依据的公开页面：只校验，不写入方案记录。
        SourceLinkValidator.requirePublicPageUrl(request.getSourceUrl());
        String requestedEntryUrl = optionalPublicPageUrl(request.getRentalEntryUrl());

        OfferConfiguration current = offerConfigurationRepository.findById(offerId)
                .orElseThrow(() -> new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE));

        // 省略入口地址时沿用库内地址：只改状态的核对不必重抄地址。
        String entryUrl = requestedEntryUrl == null ? current.getRentalEntryUrl() : requestedEntryUrl;
        OfferEntryStatus entryStatus = reviewedStatus(current, requested, entryUrl);

        // 确认可用要打开入口，必须有一条被核对的地址；核实失效只是关闭入口，不要求地址。
        if (entryStatus == OfferEntryStatus.CONFIRMED_AVAILABLE && entryUrl == null) {
            throw new BizException(ErrorCode.INVALID_SOURCE, ENTRY_URL_MESSAGE);
        }
        int updatedRows = offerConfigurationRepository.updateEntry(offerId, entryUrl, entryStatus);
        if (updatedRows == 0) {
            throw new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE);
        }
        return new OfferEntryStatusResponse(offerId, entryStatus, entryUrl);
    }

    /**
     * 写入后的入口状态：只有已确认可用的地址回落会取代请求状态，其余按规格允许的流转校验。
     */
    private OfferEntryStatus reviewedStatus(OfferConfiguration current, OfferEntryStatus requested, String entryUrl) {
        OfferEntryStatus afterAddressChange = current.entryStatusAfterEntryUrlChange(entryUrl);
        if (afterAddressChange != current.getEntryStatus()) {
            return afterAddressChange;
        }
        if (!current.getEntryStatus().canTransitionTo(requested)) {
            throw new BizException(ErrorCode.INVALID_TRANSITION, INVALID_TRANSITION_MESSAGE);
        }
        return requested;
    }

    private OfferEntryStatus requireEntryStatus(OfferEntryStatusRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_INPUT, "请求体不能为空");
        }
        String raw = request.getEntryStatus();
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.INVALID_INPUT, "入口状态不能为空");
        }
        try {
            return OfferEntryStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, ENTRY_STATUS_MESSAGE);
        }
    }

    /**
     * 官方租赁入口：未提供时返回空并由调用方沿用库内地址；提供了（含空白）就必须是合规地址。
     */
    private String optionalPublicPageUrl(String raw) {
        if (raw == null) {
            return null;
        }
        return SourceLinkValidator.requirePublicPageUrl(raw);
    }

    private long parseOfferId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.INVALID_INPUT, OFFER_ID_MESSAGE);
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.INVALID_INPUT, OFFER_ID_MESSAGE);
        }
        if (value < 1) {
            throw new BizException(ErrorCode.INVALID_INPUT, OFFER_ID_MESSAGE);
        }
        return value;
    }
}
