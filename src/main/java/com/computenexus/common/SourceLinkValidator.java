package com.computenexus.common;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * 来源链接的结构校验：判断一条来源能否作为「原始公开页面地址」写入。
 *
 * <p>按 04 票确认的口径，本类只做结构校验，不判断域名归属，也不维护厂商域名白名单：
 * 绝对地址、scheme 为 {@code http} 或 {@code https}、必须有主机名、不含空白与用户信息、
 * 长度不超过 {@code gpu_model.source_url} 的列宽。来源是否确为厂商官方页面由管理员核验。
 *
 * <p>失败一律抛出 {@link ErrorCode#INVALID_SOURCE}，供平台登记等同样需要来源校验的入口复用；
 * 各入口只需在写入前调用一次，不必各自重复判定。
 */
public final class SourceLinkValidator {

    /** 与迁移 V6 中 {@code source_url VARCHAR(1024)} 一致。 */
    public static final int MAX_LENGTH = 1024;

    private SourceLinkValidator() {
    }

    /**
     * 校验并返回可写入的来源链接：合法时原样返回，非法时抛出业务异常。
     *
     * <p>不做 trim：首尾空白与含在中间的空白同样判为不合规，避免把粘贴残留的空格写进来源字段。
     *
     * @param raw 请求中的来源链接，允许为空
     * @return 与请求一致的来源链接
     * @throws BizException 来源缺失、为空、超出长度、含空白、不是绝对 http/https 地址、
     *                      缺少主机名或含用户信息时抛出 {@link ErrorCode#INVALID_SOURCE}
     */
    public static String requirePublicPageUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid("来源链接不能为空");
        }
        if (raw.length() > MAX_LENGTH) {
            throw invalid("来源链接长度不能超过 " + MAX_LENGTH + " 字符");
        }
        if (containsWhitespace(raw)) {
            throw invalid("来源链接不能包含空白字符");
        }

        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw invalid("来源链接必须是合法的绝对地址");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw invalid("来源链接必须使用 http 或 https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("来源链接必须包含主机名");
        }
        if (uri.getRawUserInfo() != null) {
            throw invalid("来源链接不能包含用户信息");
        }
        return raw;
    }

    private static boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_SOURCE, message);
    }
}
