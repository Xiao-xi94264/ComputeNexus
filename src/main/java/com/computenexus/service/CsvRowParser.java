package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

/**
 * CSV 文本解析：把导入请求体拆成表头与数据行，只负责格式，不解释列含义。
 *
 * <p>口径（已确认的「自定，待复核」项）：UTF-8 文本，逗号分隔，首行为表头；
 * 字段可用双引号包裹，引号内用两个连续双引号转义，不带引号的字段去除首尾空白；
 * 空行跳过；不支持引号内跨行。
 *
 * <p>格式问题——请求体缺失或为空、引号不闭合、未闭合前出现逗号或换行等——一律抛出
 * {@link ErrorCode#INVALID_CSV}；列内容的问题不属于格式错误，由各行的拒绝回执给出原因。
 */
public final class CsvRowParser {

    private static final char FIELD_SEPARATOR = ',';

    private static final char QUOTE = '"';

    private CsvRowParser() {
    }

    /**
     * 解析 CSV 文本为行列表，第一项是表头，其余为数据行。
     *
     * @param csv 请求体原文，允许为空
     * @return 非空的行列表：至少包含表头，数据行可为零条
     * @throws BizException 文本缺失、为空或格式无法解析时抛出 {@link ErrorCode#INVALID_CSV}
     */
    public static List<List<String>> parse(String csv) {
        if (csv == null || csv.isBlank()) {
            throw invalidCsv("CSV 内容不能为空");
        }
        // 去除 UTF-8 BOM，避免表头首列名带上不可见字符而判为不符。
        String text = csv.startsWith("\uFEFF") ? csv.substring(1) : csv;

        List<List<String>> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                rows.add(parseLine(line, lineNumber));
            }
        } catch (IOException e) {
            // StringReader 不抛 IOException；保留兜底以免签名扩散。
            throw new BizException(ErrorCode.INTERNAL_ERROR, "CSV 读取失败");
        }
        return rows;
    }

    private static List<String> parseLine(String line, int lineNumber) {
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean quotedField = false;
        boolean fieldStarted = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == QUOTE) {
                    if (i + 1 < line.length() && line.charAt(i + 1) == QUOTE) {
                        field.append(QUOTE);
                        i++;
                    } else {
                        inQuotes = false;
                        // 闭合引号后必须紧跟分隔符或行尾："abc"def 这类后缀字符判为格式错误。
                        if (i + 1 < line.length() && line.charAt(i + 1) != FIELD_SEPARATOR) {
                            throw invalidCsv("CSV 第 " + lineNumber + " 行格式错误：闭合引号后必须是分隔符或行尾");
                        }
                    }
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == QUOTE) {
                if (!fieldStarted) {
                    inQuotes = true;
                    quotedField = true;
                    fieldStarted = true;
                } else {
                    throw invalidCsv("CSV 第 " + lineNumber + " 行格式错误：字段中的引号必须转义");
                }
            } else if (c == FIELD_SEPARATOR) {
                fields.add(endField(field, quotedField));
                field = new StringBuilder();
                quotedField = false;
                fieldStarted = false;
            } else {
                field.append(c);
                fieldStarted = true;
            }
        }
        if (inQuotes) {
            throw invalidCsv("CSV 第 " + lineNumber + " 行格式错误：引号未闭合");
        }
        fields.add(endField(field, quotedField));
        return fields;
    }

    private static String endField(StringBuilder field, boolean quotedField) {
        // 带引号的字段保留原文；不带引号的字段去除首尾空白，容忍粘贴残留。
        return quotedField ? field.toString() : field.toString().trim();
    }

    private static BizException invalidCsv(String message) {
        return new BizException(ErrorCode.INVALID_CSV, message);
    }
}
