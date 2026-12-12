package com.computenexus.dto;

import java.util.List;

/**
 * CSV 导入的整批回执：按数据行序逐条给出处理结果。
 *
 * <p>批内各行独立处理：合法行照常入库，失败行保留原数据并给出原因，不影响其他行
 * （规格第 4 节「逐条返回已登记、原样重复或拒绝及原因」）。整批性的失败
 * （{@code INVALID_CSV}、{@code BATCH_TOO_LARGE}）不返回本结构，直接按错误码返回。
 */
public class CsvImportResponse {

    private final List<CsvImportRowResult> items;

    public CsvImportResponse(List<CsvImportRowResult> items) {
        this.items = List.copyOf(items);
    }

    public List<CsvImportRowResult> getItems() {
        return items;
    }
}
