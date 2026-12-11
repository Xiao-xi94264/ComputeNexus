package com.computenexus.dto;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;

/**
 * 分页入参。页码从 1 开始，单页默认 20 条、最多 100 条。
 *
 * <p>查询入口一律按字符串接收分页参数，再由本类统一解析：
 * 非法取值返回 {@link ErrorCode#INVALID_INPUT}，不落到容器的默认错误页。
 * 公开方案列表与管理员采集记录查询共用同一套分页约定（规格第 5 节）。
 */
public record PageQuery(int page, int pageSize) {

    /** 默认页码。 */
    private static final int DEFAULT_PAGE = 1;

    /** 默认单页条数。 */
    private static final int DEFAULT_PAGE_SIZE = 20;

    /** 单页最多条数。 */
    private static final int MAX_PAGE_SIZE = 100;

    /**
     * 解析分页参数；空白视为未传，取默认值。
     *
     * @throws BizException 取值非数字、页码小于 1 或分页大小不在 1 到 100 之间时返回
     *                      {@link ErrorCode#INVALID_INPUT}
     */
    public static PageQuery of(String rawPage, String rawPageSize) {
        return new PageQuery(parsePage(rawPage), parsePageSize(rawPageSize));
    }

    /**
     * 本页的起始偏移量。页码可能很大，用 long 计算，避免乘法溢出成负数而回到第一页。
     */
    public long offset() {
        return (long) (page - 1) * pageSize;
    }

    /**
     * 总页数：按单页条数向上取整，无记录时为 0。
     */
    public int totalPages(long totalItems) {
        return totalItems == 0 ? 0 : (int) ((totalItems + pageSize - 1) / pageSize);
    }

    private static int parsePage(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PAGE;
        }
        int value = parseInt(raw, "页码必须是大于 0 的整数");
        if (value < 1) {
            throw invalidInput("页码必须从 1 开始");
        }
        return value;
    }

    private static int parsePageSize(String raw) {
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

    private static int parseInt(String raw, String message) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw invalidInput(message);
        }
    }

    private static BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
