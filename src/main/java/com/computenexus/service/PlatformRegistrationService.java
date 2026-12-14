package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Platform;
import com.computenexus.dto.PlatformRegistrationRequest;
import com.computenexus.dto.PlatformRegistrationResponse;
import com.computenexus.mapper.PlatformRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;

/**
 * 第三方平台登记及国内业务范围核验。
 *
 * <p>入参校验集中在服务层：名称必须有值，来源链接必须是可核对的 http/https 绝对地址，
 * 报价有效期必须是正整数小时；未指定时按规格第 5 节默认 24 小时生效。
 *
 * <p>判重以来源链接为准：先查库判重，数据库唯一约束 {@code uk_platform_source_url} 作为最终兜底，
 * 捕获唯一约束违反同样返回 {@link ErrorCode#PLATFORM_EXISTS}，不会留下第二条记录。
 */
@Service
public class PlatformRegistrationService {

    /** 报价有效期的默认值（小时），规格第 5 节。 */
    private static final int DEFAULT_QUOTE_VALIDITY_HOURS = 24;

    /** 名称在数据库 VARCHAR(255) 列上的长度上限。 */
    private static final int MAX_NAME_LENGTH = 255;

    /** 来源链接在数据库 VARCHAR(1024) 列上的长度上限。 */
    private static final int MAX_SOURCE_URL_LENGTH = 1024;

    private static final String PLATFORM_EXISTS_MESSAGE = "该来源链接的第三方平台已登记";

    private static final String SOURCE_REQUIRED_MESSAGE = "来源链接不能为空";

    private static final String SOURCE_NOT_PUBLIC_PAGE_MESSAGE =
            "来源链接必须是可核对的 http 或 https 公开页面地址";

    private static final String SOURCE_TOO_LONG_MESSAGE =
            "来源链接长度不能超过 " + MAX_SOURCE_URL_LENGTH + " 个字符";

    private final PlatformRepository platformRepository;

    public PlatformRegistrationService(PlatformRepository platformRepository) {
        this.platformRepository = platformRepository;
    }

    /**
     * 登记第三方平台。
     *
     * @param request 名称、来源链接与可选报价有效期
     * @return 平台编号与本次生效的报价有效期
     * @throws BizException 入参缺失或越界返回 {@link ErrorCode#INVALID_INPUT}；
     *                      来源链接不合规返回 {@link ErrorCode#INVALID_SOURCE}；
     *                      来源链接已登记返回 {@link ErrorCode#PLATFORM_EXISTS}
     */
    @Transactional
    public PlatformRegistrationResponse register(PlatformRegistrationRequest request) {
        if (request == null) {
            throw invalidInput("请求体不能为空");
        }

        String name = requireName(request.getName());
        String sourceUrl = requireCompliantSourceUrl(request.getSourceUrl());
        int quoteValidityHours = requireQuoteValidityHours(request.getQuoteValidityHours());

        Optional<Platform> existing = platformRepository.findBySourceUrl(sourceUrl);
        if (existing.isPresent()) {
            throw platformExists();
        }

        Platform platform = new Platform(name, sourceUrl, quoteValidityHours);
        platform.setMainlandChinaVerified(Boolean.TRUE.equals(request.getMainlandChinaVerified()));
        try {
            Platform saved = platformRepository.save(platform);
            return responseOf(saved);
        } catch (DuplicateKeyException e) {
            // 并发登记同一来源链接时，数据库唯一约束兜底判重。
            throw platformExists();
        }
    }

    @Transactional
    public PlatformRegistrationResponse updateMainlandChinaVerification(Long platformId, Boolean verified) {
        if (platformId == null || platformId < 1 || verified == null) {
            throw invalidInput("必须提供有效平台编号和 mainlandChinaVerified");
        }

        platformRepository.updateMainlandChinaVerification(platformId, verified);
        Platform platform = platformRepository.findById(platformId)
                .orElseThrow(() -> new BizException(ErrorCode.PLATFORM_NOT_FOUND, "第三方平台不存在"));
        return responseOf(platform);
    }

    private PlatformRegistrationResponse responseOf(Platform platform) {
        return new PlatformRegistrationResponse(platform.getId(), platform.getName(), platform.getSourceUrl(),
                platform.getQuoteValidityHours(), platform.isMainlandChinaVerified());
    }

    private String requireName(String rawName) {
        String name = trimToNull(rawName);
        if (name == null) {
            throw invalidInput("平台名称不能为空");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw invalidInput("平台名称长度不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        return name;
    }

    /**
     * 校验并归一化来源链接：必须是带主机的 http/https 绝对地址。
     *
     * <p>来源链接的用途是核对平台数据，因此相对地址、其他协议、缺少主机的地址都视为不合规，
     * 统一返回 {@link ErrorCode#INVALID_SOURCE}。
     */
    private String requireCompliantSourceUrl(String rawSourceUrl) {
        String sourceUrl = trimToNull(rawSourceUrl);
        if (sourceUrl == null) {
            throw invalidSource(SOURCE_REQUIRED_MESSAGE);
        }
        if (sourceUrl.length() > MAX_SOURCE_URL_LENGTH) {
            throw invalidSource(SOURCE_TOO_LONG_MESSAGE);
        }

        URI uri;
        try {
            uri = new URI(sourceUrl);
        } catch (URISyntaxException e) {
            throw invalidSource(SOURCE_NOT_PUBLIC_PAGE_MESSAGE);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !isHttpScheme(scheme)) {
            throw invalidSource(SOURCE_NOT_PUBLIC_PAGE_MESSAGE);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalidSource(SOURCE_NOT_PUBLIC_PAGE_MESSAGE);
        }
        return sourceUrl;
    }

    private boolean isHttpScheme(String scheme) {
        String normalized = scheme.toLowerCase(Locale.ROOT);
        return "http".equals(normalized) || "https".equals(normalized);
    }

    /**
     * 报价有效期：未指定时取默认 24 小时；显式给出时必须为正整数小时。
     */
    private int requireQuoteValidityHours(Integer rawQuoteValidityHours) {
        if (rawQuoteValidityHours == null) {
            return DEFAULT_QUOTE_VALIDITY_HOURS;
        }
        if (rawQuoteValidityHours < 1) {
            throw invalidInput("报价有效期必须是大于 0 的整数小时");
        }
        return rawQuoteValidityHours;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }

    private BizException invalidSource(String message) {
        return new BizException(ErrorCode.INVALID_SOURCE, message);
    }

    private BizException platformExists() {
        return new BizException(ErrorCode.PLATFORM_EXISTS, PLATFORM_EXISTS_MESSAGE);
    }
}
