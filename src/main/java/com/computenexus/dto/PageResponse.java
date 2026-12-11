package com.computenexus.dto;

import java.util.List;

/**
 * 分页结果。页码从 1 开始；总页数按单页上限向上取整，无记录时为 0。
 */
public record PageResponse<T>(List<T> items, int page, int pageSize, long totalItems, int totalPages) {
}
