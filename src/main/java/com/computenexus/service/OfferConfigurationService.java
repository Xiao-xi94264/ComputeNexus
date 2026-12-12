package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.SourceLinkValidator;
import com.computenexus.domain.GpuModel;
import com.computenexus.domain.OfferConfiguration;
import com.computenexus.domain.OfferEntryStatus;
import com.computenexus.domain.Platform;
import com.computenexus.dto.OfferConfigurationRequest;
import com.computenexus.dto.OfferConfigurationResponse;
import com.computenexus.mapper.GpuModelRepository;
import com.computenexus.mapper.OfferConfigurationRepository;
import com.computenexus.mapper.PlatformRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 算力租赁方案配置维护：管理员为既定第三方平台与 GPU 型号登记卡数、配套配置、来源链接和官方租赁入口。
 *
 * <p>校验顺序固定：编号格式 → 请求体（引用编号、卡数、配套配置、地址）→ 记录存在性 → 写入。
 * 入参问题先于数据库访问报出；更新在写入前完成全部校验，校验失败时不会触碰原记录。
 * 存在性按「路径资源先于请求体引用」判定：更新的方案不存在时返回 {@code OFFER_NOT_FOUND}，
 * 即使请求体引用的平台或型号也不存在。
 *
 * <p>来源链接必填，官方租赁入口可省略：入口地址尚未提供的方案仍是一条待核验配置，
 * 与 V6 的 {@code rental_entry_url} 可空一致；提供时按同一结构校验判定。
 *
 * <p>唯一性由 V6 的组合唯一约束保证，撞约束时转成 {@code DUPLICATE_RECORD}，不在应用内先查后写，
 * 避免并发写入同一组合时留下第二条记录。
 *
 * <p>入口状态不由请求指定：新建固定为尚未确认可用；更新的地址变更回落按规格 2.3 与第 4 节，
 * 仅对已确认可用的入口生效，其余状态保留原值。
 */
@Service
public class OfferConfigurationService {

    /** 与 V6 迁移 {@code offer.configuration VARCHAR(500)} 一致。 */
    private static final int CONFIGURATION_MAX_LENGTH = 500;

    private static final String OFFER_ID_MESSAGE = "方案编号必须是正整数";

    private static final String OFFER_NOT_FOUND_MESSAGE = "算力租赁方案不存在";

    private static final String PLATFORM_NOT_FOUND_MESSAGE = "第三方平台不存在";

    private static final String GPU_MODEL_NOT_FOUND_MESSAGE = "GPU 型号不存在";

    private final OfferConfigurationRepository offerConfigurationRepository;

    private final PlatformRepository platformRepository;

    private final GpuModelRepository gpuModelRepository;

    public OfferConfigurationService(OfferConfigurationRepository offerConfigurationRepository,
                                     PlatformRepository platformRepository,
                                     GpuModelRepository gpuModelRepository) {
        this.offerConfigurationRepository = offerConfigurationRepository;
        this.platformRepository = platformRepository;
        this.gpuModelRepository = gpuModelRepository;
    }

    /**
     * 新建算力租赁方案，入口状态固定为尚未确认可用。
     *
     * @throws BizException 引用编号、卡数或配套配置不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源链接或入口地址不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      引用的平台或 GPU 型号不存在返回 {@link ErrorCode#PLATFORM_NOT_FOUND} 或
     *                      {@link ErrorCode#GPU_MODEL_NOT_FOUND}；
     *                      组合与既有方案重复返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    @Transactional
    public OfferConfigurationResponse create(OfferConfigurationRequest request) {
        OfferConfiguration offer = validate(request);
        Platform platform = requirePlatform(offer.getPlatformId());
        GpuModel gpuModel = requireGpuModel(offer.getGpuModelId());
        offer.setEntryStatus(OfferEntryStatus.UNCONFIRMED);

        long offerId;
        try {
            offerId = offerConfigurationRepository.insert(offer);
        } catch (DuplicateKeyException e) {
            throw duplicateCombination();
        }
        offer.setId(offerId);
        return OfferConfigurationResponse.of(offer, platform, gpuModel);
    }

    /**
     * 按编号原位更新算力租赁方案配置。
     *
     * <p>入口状态保留原值；仅当原状态为已确认可用且入口地址发生变化时回到尚未确认可用，
     * 等管理员核对新地址（规格第 4 节）。
     *
     * @throws BizException 编号非法、引用编号、卡数或配套配置不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源链接或入口地址不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      方案不存在返回 {@link ErrorCode#OFFER_NOT_FOUND}；
     *                      引用的平台或 GPU 型号不存在返回 {@link ErrorCode#PLATFORM_NOT_FOUND} 或
     *                      {@link ErrorCode#GPU_MODEL_NOT_FOUND}；
     *                      组合与其他方案冲突返回 {@link ErrorCode#DUPLICATE_RECORD}
     */
    @Transactional
    public OfferConfigurationResponse update(String rawOfferId, OfferConfigurationRequest request) {
        long offerId = parseOfferId(rawOfferId);
        // 校验在写入前完成：入参不合规或来源不合规时，原记录不会被更新语句碰到。
        OfferConfiguration offer = validate(request);
        OfferConfiguration current = offerConfigurationRepository.findById(offerId)
                .orElseThrow(() -> new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE));
        Platform platform = requirePlatform(offer.getPlatformId());
        GpuModel gpuModel = requireGpuModel(offer.getGpuModelId());

        offer.setEntryStatus(current.entryStatusAfterEntryUrlChange(offer.getRentalEntryUrl()));
        int updatedRows;
        try {
            updatedRows = offerConfigurationRepository.update(offerId, offer);
        } catch (DuplicateKeyException e) {
            throw duplicateCombination();
        }
        if (updatedRows == 0) {
            throw new BizException(ErrorCode.OFFER_NOT_FOUND, OFFER_NOT_FOUND_MESSAGE);
        }
        offer.setId(offerId);
        return OfferConfigurationResponse.of(offer, platform, gpuModel);
    }

    /**
     * 校验方案配置请求并返回可直接写入的方案对象，不做任何写入。
     *
     * <p>供本服务的新建与更新复用，也供 CSV 导入在按方案组合查找既有记录前先取得
     * 规整后的字段（规格第 4 节：CSV 行逐条应用第 2 节规则，校验口径与单条维护一致）。
     *
     * @throws BizException 引用编号、卡数或配套配置不合法返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源链接或入口地址不合规返回 {@link ErrorCode#INVALID_SOURCE}
     */
    public OfferConfiguration validate(OfferConfigurationRequest request) {
        return validated(request);
    }

    private OfferConfiguration validated(OfferConfigurationRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }
        OfferConfiguration offer = new OfferConfiguration();
        offer.setPlatformId(requirePositiveId(request.getPlatformId(), "第三方平台编号"));
        offer.setGpuModelId(requirePositiveId(request.getGpuModelId(), "GPU 型号编号"));
        offer.setGpuCount(requireGpuCount(request.getGpuCount()));
        offer.setConfiguration(requireText(request.getConfiguration(), "配套配置", CONFIGURATION_MAX_LENGTH));
        offer.setSourceUrl(SourceLinkValidator.requirePublicPageUrl(request.getSourceUrl()));
        offer.setRentalEntryUrl(optionalPublicPageUrl(request.getRentalEntryUrl()));
        return offer;
    }

    /**
     * 官方租赁入口：未提供时保留为空；提供了（含空白）就必须是合规的公开页面地址。
     */
    private String optionalPublicPageUrl(String raw) {
        if (raw == null) {
            return null;
        }
        return SourceLinkValidator.requirePublicPageUrl(raw);
    }

    private Platform requirePlatform(long platformId) {
        return platformRepository.findById(platformId)
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, PLATFORM_NOT_FOUND_MESSAGE));
    }

    private GpuModel requireGpuModel(long gpuModelId) {
        return gpuModelRepository.findById(gpuModelId)
                .orElseThrow(() -> new BizException(ErrorCode.GPU_MODEL_NOT_FOUND, GPU_MODEL_NOT_FOUND_MESSAGE));
    }

    private long requirePositiveId(Long raw, String field) {
        if (raw == null) {
            throw invalidInput(field + "不能为空");
        }
        if (raw < 1) {
            throw invalidInput(field + "必须是正整数");
        }
        return raw;
    }

    private int requireGpuCount(Integer raw) {
        if (raw == null) {
            throw invalidInput("卡数不能为空");
        }
        if (raw < 1) {
            throw invalidInput("卡数必须大于 0");
        }
        return raw;
    }

    private String requireText(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw invalidInput(field + "不能为空");
        }
        String value = raw.trim();
        if (value.length() > maxLength) {
            throw invalidInput(field + "长度不能超过 " + maxLength + " 字符");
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

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    private BizException duplicateCombination() {
        return new BizException(ErrorCode.DUPLICATE_RECORD, "同一平台下的来源链接、GPU 型号、卡数与配套配置已登记");
    }
}
