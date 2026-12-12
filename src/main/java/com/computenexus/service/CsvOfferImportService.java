package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.dto.CsvImportResponse;
import com.computenexus.dto.CsvImportRowResult;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CSV 逐条导入算力租赁方案及参考报价。
 *
 * <p>处理顺序固定：解析 CSV（格式问题 {@code INVALID_CSV}）→ 核对数据行数
 * （超过 {@value #MAX_DATA_ROWS} 条返回 {@code BATCH_TOO_LARGE}，整批零写入）→
 * 按数据行序逐行处理。行数核对发生在任何一行写入之前，因此超限批次不会落库。
 *
 * <p>每行交给 {@link CsvOfferImportRowProcessor} 在独立事务中处理：失败行保留原数据，
 * 其余合法行继续处理；本方法在事务之外捕获业务异常并生成拒绝回执
 * （规格第 4 节「逐条返回已登记、原样重复或拒绝及原因」）。
 *
 * <p>列格式为已确认的「自定，待复核」口径：首行表头固定为 platformId、gpuModelId、gpuCount、
 * configuration、offerSourceUrl、rentalEntryUrl、quoteSourceUrl、verifiedAt、currency、
 * billingMode、unitPrice、fixedFee、billingQuantity、mandatoryFee，顺序固定，
 * rentalEntryUrl 等可缺失项留空即缺失。本票仅覆盖算力租赁方案与参考报价，
 * GPU 参数与专业评测不在 CSV 列内。
 */
@Service
public class CsvOfferImportService {

    /** 单批数据行上限（规格第 5 节：超出上限整批拒绝）。 */
    static final int MAX_DATA_ROWS = 100;

    private static final List<String> EXPECTED_HEADER = List.of("platformId", "gpuModelId", "gpuCount",
            "configuration", "offerSourceUrl", "rentalEntryUrl", "quoteSourceUrl", "verifiedAt",
            "currency", "billingMode", "unitPrice", "fixedFee", "billingQuantity", "mandatoryFee");

    private final CsvOfferImportRowProcessor rowProcessor;

    public CsvOfferImportService(CsvOfferImportRowProcessor rowProcessor) {
        this.rowProcessor = rowProcessor;
    }

    /**
     * 逐条导入一批 CSV 数据。
     *
     * @param csv 请求体原文，允许为空
     * @return 整批回执：每个数据行一条处理结果
     * @throws BizException CSV 无法解析返回 {@link ErrorCode#INVALID_CSV}；
     *                      数据行超过上限返回 {@link ErrorCode#BATCH_TOO_LARGE}
     */
    public CsvImportResponse importCsv(String csv) {
        List<List<String>> table = CsvRowParser.parse(csv);
        requireHeader(table);

        List<List<String>> dataRows = table.subList(1, table.size());
        if (dataRows.size() > MAX_DATA_ROWS) {
            throw new BizException(ErrorCode.BATCH_TOO_LARGE,
                    "CSV 数据行不能超过 " + MAX_DATA_ROWS + " 条");
        }

        List<CsvImportRowResult> results = new ArrayList<>(dataRows.size());
        for (int index = 0; index < dataRows.size(); index++) {
            int rowNumber = index + 1;
            results.add(importRow(rowNumber, dataRows.get(index)));
        }
        return new CsvImportResponse(results);
    }

    private CsvImportRowResult importRow(int rowNumber, List<String> fields) {
        Map<String, String> row = new HashMap<>();
        for (int column = 0; column < EXPECTED_HEADER.size(); column++) {
            row.put(EXPECTED_HEADER.get(column), fields.get(column));
        }
        try {
            return rowProcessor.importRow(rowNumber, row);
        } catch (BizException e) {
            // 行事务已在处理器边界回滚：失败行零写入，保留原数据并给出原因。
            return CsvImportRowResult.rejected(rowNumber, e.getErrorCode().getCode(), e.getMessage());
        }
    }

    private void requireHeader(List<List<String>> table) {
        List<String> header = table.get(0);
        if (!EXPECTED_HEADER.equals(header)) {
            throw new BizException(ErrorCode.INVALID_CSV,
                    "CSV 表头必须是 " + String.join(",", EXPECTED_HEADER));
        }
        for (List<String> dataRow : table.subList(1, table.size())) {
            if (dataRow.size() != EXPECTED_HEADER.size()) {
                throw new BizException(ErrorCode.INVALID_CSV,
                        "CSV 数据行的列数必须为 " + EXPECTED_HEADER.size());
            }
        }
    }
}
