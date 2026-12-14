package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.Offer;
import com.computenexus.dto.CostEstimateResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Iterator;
import java.util.Map;

/**
 * 用户已确认的必须满足的条件：解析、校验与逐方案核对。
 *
 * <p>条件以 JSON 对象保存并原样返回，本类只读取其中已支持字段，不重写用户的结构。
 * 支持两类条件：
 *
 * <ol>
 *   <li>可核实：{@code gpuCount}（指定卡数，按方案卡数精确相等）、
 *       {@code maxTotalCost}（总费用上限，不超过本次预算币种下的预计总费用）；</li>
 *   <li>无法核实：{@code minGpuMemoryGb}（最低显存）、{@code minCpu}、{@code minMemory}、
 *       {@code minStorage}。显存只在 {@code gpu_model.parameters} 自由文本里，配套配置
 *       （CPU、内存、存储）只有 {@code offer.configuration} 自由文本；3-3 票已确认不解析
 *       自由文本，同类要求的匹配结果为 UNDETERMINED，不计达标也不计不达标。
 *       本票据此不把无法核实当作达标证据：含这类条件的请求保留原条件，但不产生任何
 *       「已满足」的候选（用户确认口径：201 + 无匹配方案）。</li>
 * </ol>
 *
 * <p>未列出的条件字段一律拒绝（{@link ErrorCode#INVALID_INPUT}），避免静默忽略用户提出的
 * 必须条件而把结果当成已满足——那等同于自动放宽条件。
 */
public final class RecommendationConditions {

    /** 必须满足的条件以 JSON 保存到 V7 的 VARCHAR(2000) 列。 */
    static final int MAX_JSON_LENGTH = 2000;

    private static final String NOT_OBJECT_MESSAGE = "必须满足的条件必须是 JSON 对象";

    private static final String UNSUPPORTED_FIELD_MESSAGE = "必须满足的条件暂不支持字段：";

    private static final String GPU_COUNT_MESSAGE = "必须满足的条件 gpuCount 必须是大于 0 的整数";

    private static final String MAX_TOTAL_COST_MESSAGE = "必须满足的条件 maxTotalCost 必须是大于 0 的金额";

    private static final String MIN_GPU_MEMORY_MESSAGE = "必须满足的条件 minGpuMemoryGb 必须是大于 0 的数值";

    private static final String CONFIGURATION_MESSAGE = "必须满足的条件 %s 必须是非空文本";

    /** 用户没有提出任何必须条件：全部可核实条件为空，不存在无法核实条件。 */
    public static final RecommendationConditions NONE =
            new RecommendationConditions(null, null, false, null, null, null);

    private final Integer gpuCount;

    private final BigDecimal maxTotalCost;

    /** 是否提出了最低显存要求。显存无结构化字段，只能标记存在，不能比较。 */
    private final boolean minGpuMemoryGbRequired;

    private final String minCpu;

    private final String minMemory;

    private final String minStorage;

    private RecommendationConditions(Integer gpuCount, BigDecimal maxTotalCost, boolean minGpuMemoryGbRequired,
                                    String minCpu, String minMemory, String minStorage) {
        this.gpuCount = gpuCount;
        this.maxTotalCost = maxTotalCost;
        this.minGpuMemoryGbRequired = minGpuMemoryGbRequired;
        this.minCpu = minCpu;
        this.minMemory = minMemory;
        this.minStorage = minStorage;
    }

    /**
     * 解析请求中的必须满足的条件。缺失或空对象表示用户没有提出必须条件。
     *
     * @param node 请求中的 JSON 结构，可为 {@code null}
     * @return 解析后的条件；没有任何条件字段时返回 {@link #NONE}
     * @throws BizException 条件不是对象、字段不受支持或字段值不合法时返回
     *                      {@link ErrorCode#INVALID_INPUT}
     */
    public static RecommendationConditions parse(JsonNode node) {
        if (node == null || node.isNull()) {
            return NONE;
        }
        if (!node.isObject()) {
            throw invalid(NOT_OBJECT_MESSAGE);
        }

        Integer gpuCount = null;
        BigDecimal maxTotalCost = null;
        boolean minGpuMemoryGbRequired = false;
        String minCpu = null;
        String minMemory = null;
        String minStorage = null;

        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            JsonNode value = field.getValue();
            // 显式 null 与未提供等价：用户没有就该条件给出要求。
            if (value == null || value.isNull()) {
                continue;
            }
            switch (name) {
                case "gpuCount" -> gpuCount = requireGpuCount(value);
                case "maxTotalCost" -> maxTotalCost = requirePositiveAmount(value, MAX_TOTAL_COST_MESSAGE);
                // 显存没有结构化字段，用户可能写 24 或「24GB」；两种写法都保留原条件，
                // 匹配结果一律无法核实（见类注释），不因写法不同拒绝整单。
                case "minGpuMemoryGb" -> {
                    requireUnverifiableMemory(value);
                    minGpuMemoryGbRequired = true;
                }
                case "minCpu" -> minCpu = requireText(value, "minCpu");
                case "minMemory" -> minMemory = requireText(value, "minMemory");
                case "minStorage" -> minStorage = requireText(value, "minStorage");
                default -> throw invalid(UNSUPPORTED_FIELD_MESSAGE + name);
            }
        }

        if (gpuCount == null && maxTotalCost == null && !minGpuMemoryGbRequired
                && minCpu == null && minMemory == null && minStorage == null) {
            return NONE;
        }
        return new RecommendationConditions(gpuCount, maxTotalCost, minGpuMemoryGbRequired,
                minCpu, minMemory, minStorage);
    }

    /** 记录已知差距，以及无法从结构化数据核实的条件。 */
    void explainGaps(Offer offer, CostEstimateResponse cost, String budgetCurrency, ArrayNode gaps) {
        if (gpuCount != null && offer.getGpuCount() != gpuCount) {
            gaps.addObject().put("field", "gpuCount").put("reason", "DIFFERENT_VALUE")
                    .put("expected", gpuCount).put("actual", offer.getGpuCount())
                    .put("difference", (long) offer.getGpuCount() - gpuCount);
        }
        if (Boolean.FALSE.equals(BudgetEligibility.withinBudget(cost, maxTotalCost, budgetCurrency))) {
            addAmountGap(gaps, "maxTotalCost", maxTotalCost, cost.estimatedTotalCost());
        }
        if (minGpuMemoryGbRequired) {
            addUnverifiable(gaps, "minGpuMemoryGb");
        }
        if (minCpu != null) {
            addUnverifiable(gaps, "minCpu");
        }
        if (minMemory != null) {
            addUnverifiable(gaps, "minMemory");
        }
        if (minStorage != null) {
            addUnverifiable(gaps, "minStorage");
        }
    }

    static void addAmountGap(ArrayNode gaps, String field, BigDecimal limit, BigDecimal total) {
        // 差额用于解释，使用有限精度避免展开极小金额中的指数。筛选仍比较原值。
        gaps.addObject().put("field", field).put("reason", "OVER_LIMIT")
                .put("expected", limit).put("actual", total)
                .put("difference", total.subtract(limit, MathContext.DECIMAL128));
    }

    private static void addUnverifiable(ArrayNode gaps, String field) {
        gaps.addObject().put("field", field).put("reason", "UNVERIFIABLE");
    }

    /**
     * 无法核实的显存要求：接受数值（24）或带单位的文本（「24GB」），只校验写法是否成形。
     * 两种写法都保留在请求原文里，匹配结果不做数值比较。
     */
    private static void requireUnverifiableMemory(JsonNode value) {
        if (value.isNumber()) {
            if (value.decimalValue().signum() > 0) {
                return;
            }
            throw invalid(MIN_GPU_MEMORY_MESSAGE);
        }
        if (value.isTextual() && !value.textValue().isBlank()) {
            return;
        }
        throw invalid(MIN_GPU_MEMORY_MESSAGE);
    }

    private static Integer requireGpuCount(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1) {
            throw invalid(GPU_COUNT_MESSAGE);
        }
        return value.intValue();
    }

    private static BigDecimal requirePositiveAmount(JsonNode value, String message) {
        if (!value.isNumber()) {
            throw invalid(message);
        }
        BigDecimal amount = value.decimalValue();
        if (amount.signum() <= 0) {
            throw invalid(message);
        }
        return amount;
    }

    private static String requireText(JsonNode value, String field) {
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw invalid(CONFIGURATION_MESSAGE.formatted(field));
        }
        return value.textValue().trim();
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
