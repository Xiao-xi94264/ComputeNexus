package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 用户已确认的排序偏好：解析、校验与在满足必须条件的候选中逐项比较排序。
 *
 * <p>偏好沿用 01 票夹具结构：JSON 数组按用户给出的优先顺序逐项比较，支持两类偏好：
 *
 * <ol>
 *   <li>{@code GPU_MODEL}（优先型号）：与方案 GPU 型号名按去首尾空白后的精确相等匹配
 *       （03 票已确认口径），型号名不完全相同的候选不归入优先组；</li>
 *   <li>{@code LOWEST_TOTAL_COST}（较低费用）：按预计总费用升序，只比较同币种候选；
 *       异币种候选之间不做任何金额直接比价，交给后续偏好或稳定顺序。</li>
 * </ol>
 *
 * <p>全部偏好比较后仍并列（同序位）的候选按方案编号升序稳定排列（规格第 2 节与
 * 规格复核清单「总费用相同按方案编号排列」）。排序只调整顺序，不改变调用方的候选资格
 * 与用户条件；发起选型（02 票筛选后）与 04 票回答追问后的重新筛选共用同一实现，
 * 保证两条路径的排序口径一致。
 *
 * <p>未知偏好类型、未知字段或结构不合法一律 {@link ErrorCode#INVALID_INPUT}（03 票已确认），
 * 不静默忽略用户提出的偏好——忽略一条偏好等同于无视用户确认的优先顺序。
 */
public final class RecommendationSortPreferences {

    private static final String NOT_ARRAY_MESSAGE = "排序偏好必须是 JSON 数组";

    private static final String NOT_OBJECT_MESSAGE = "排序偏好每一项必须是 JSON 对象";

    private static final String UNSUPPORTED_FIELD_MESSAGE = "排序偏好暂不支持字段：";

    private static final String UNSUPPORTED_TYPE_MESSAGE = "排序偏好暂不支持类型：";

    private static final String TYPE_TEXT_MESSAGE = "排序偏好 type 必须是非空白文本";

    private static final String GPU_MODEL_VALUE_MESSAGE = "排序偏好 GPU_MODEL 必须携带非空白的型号名";

    private static final String COST_VALUE_MESSAGE = "排序偏好 LOWEST_TOTAL_COST 不接受 value 字段";

    private static final String TYPE_GPU_MODEL = "GPU_MODEL";

    private static final String TYPE_LOWEST_TOTAL_COST = "LOWEST_TOTAL_COST";

    private static final String TYPE_STABLE_ORDER = "STABLE_ORDER";

    /** 用户没有提出任何排序偏好：结果保持方案编号升序的稳定顺序。 */
    private static final RecommendationSortPreferences NONE =
            new RecommendationSortPreferences(List.of());

    /** 一条已解析的偏好：type 决定比较方式，value 仅 GPU_MODEL 使用。 */
    private record Preference(String type, String value) {
    }

    /**
     * 参与排序的一条候选：偏好比较所需的全部口径。
     *
     * @param gpuModelName       方案的 GPU 型号名，来自联查展示字段
     * @param estimatedTotalCost 预计总费用，调用方已保证完整非空
     * @param currency           预计总费用的币种，非空
     * @param offerId            方案编号，同序位的稳定排列依据
     */
    public record Candidate(String gpuModelName, BigDecimal estimatedTotalCost,
                            String currency, long offerId) {
    }

    private final List<Preference> preferences;

    private RecommendationSortPreferences(List<Preference> preferences) {
        this.preferences = preferences;
    }

    /**
     * 解析请求中的排序偏好。缺失或空数组表示用户没有提出排序偏好。
     *
     * @param node 请求中的 JSON 结构，可为 {@code null}
     * @return 解析后的偏好；没有可比较项时返回空偏好
     * @throws BizException 偏好不是数组、项不是对象、类型或字段不受支持、字段值不合法时
     *                      返回 {@link ErrorCode#INVALID_INPUT}
     */
    public static RecommendationSortPreferences parse(JsonNode node) {
        if (node == null || node.isNull()) {
            return NONE;
        }
        if (!node.isArray()) {
            throw invalid(NOT_ARRAY_MESSAGE);
        }
        List<Preference> preferences = new java.util.ArrayList<>();
        for (JsonNode item : node) {
            preferences.add(parsePreference(item));
        }
        return preferences.isEmpty() ? NONE : new RecommendationSortPreferences(List.copyOf(preferences));
    }

    private static Preference parsePreference(JsonNode item) {
        if (item == null || item.isNull() || !item.isObject()) {
            throw invalid(NOT_OBJECT_MESSAGE);
        }
        String type = null;
        JsonNode value = null;
        Iterator<Map.Entry<String, JsonNode>> fields = item.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            JsonNode fieldValue = field.getValue();
            // 显式 null 与未提供等价（02 票条件的同一口径）：type 落入下方「type 缺失」错误，
            // value 视为用户没有就该项给出取值。
            if (fieldValue == null || fieldValue.isNull()) {
                if (!name.equals("value") && !name.equals("type")) {
                    throw invalid(UNSUPPORTED_FIELD_MESSAGE + name);
                }
                continue;
            }
            switch (name) {
                case "type" -> type = requireText(fieldValue, TYPE_TEXT_MESSAGE);
                case "value" -> value = fieldValue;
                default -> throw invalid(UNSUPPORTED_FIELD_MESSAGE + name);
            }
        }
        if (type == null) {
            throw invalid(UNSUPPORTED_TYPE_MESSAGE + "（type 缺失）");
        }
        return switch (type) {
            case TYPE_GPU_MODEL -> {
                if (value == null || !value.isTextual() || value.textValue().isBlank()) {
                    throw invalid(GPU_MODEL_VALUE_MESSAGE);
                }
                yield new Preference(type, value.textValue().trim());
            }
            case TYPE_LOWEST_TOTAL_COST -> {
                if (value != null) {
                    throw invalid(COST_VALUE_MESSAGE);
                }
                yield new Preference(type, null);
            }
            default -> throw invalid(UNSUPPORTED_TYPE_MESSAGE + type);
        };
    }

    /**
     * 候选比较器：按用户确认的优先顺序逐项比较。
     *
     * <p>每条偏好只区分它能区分的候选：无法区分时交由下一条偏好，全部偏好并列的候选
     * 按方案编号升序。费用偏好在同币种内比较，异币种候选不被直接比价。
     * 发起选型与 04 票补答后的重新筛选都用本比较器排列同一批候选。
     */
    public Comparator<Candidate> comparator() {
        return (left, right) -> {
            for (Preference preference : preferences) {
                int compared = compareBy(preference, left, right);
                if (compared != 0) {
                    return compared;
                }
            }
            return Long.compare(left.offerId(), right.offerId());
        };
    }

    private int compareBy(Preference preference, Candidate left, Candidate right) {
        // 解析阶段已拒绝全部未支持类型，这里不存在可用的默认分支。
        return switch (preference.type()) {
            // 优先型号：精确相等的候选排在其他候选之前；同为优先或同为非优先时不区分。
            case TYPE_GPU_MODEL -> {
                boolean leftPreferred = matchesModel(left, preference.value());
                boolean rightPreferred = matchesModel(right, preference.value());
                yield leftPreferred == rightPreferred ? 0 : (leftPreferred ? -1 : 1);
            }
            // 较低费用：只比较同币种候选；异币种不比较，交给后续偏好或稳定顺序。
            case TYPE_LOWEST_TOTAL_COST -> compareCost(left, right);
            default -> throw new IllegalStateException("未支持的偏好类型：" + preference.type());
        };
    }

    private boolean matchesModel(Candidate candidate, String preferredModel) {
        return candidate.gpuModelName() != null
                && candidate.gpuModelName().trim().equals(preferredModel);
    }

    private int compareCost(Candidate left, Candidate right) {
        if (!left.currency().trim().equals(right.currency().trim())) {
            // 异币种不做汇率换算、不做金额直接比价：交由后续偏好或方案编号稳定排列。
            return 0;
        }
        return left.estimatedTotalCost().compareTo(right.estimatedTotalCost());
    }

    /**
     * 一条候选的排序依据（词汇表「排序依据」）：逐项偏好的匹配结果与稳定顺序，
     * 解释该候选在本次结果中的排列位置。
     *
     * <p>排序依据只做解释展示，不参与任何筛选或排序判定。
     *
     * @param candidate 已排序序列中的候选
     * @param mapper    用于生成 JSON 的共享 ObjectMapper
     * @return JSON 数组文本：每条用户偏好一项（含本行匹配结果），末项为稳定顺序
     */
    public String sortBasisFor(Candidate candidate, ObjectMapper mapper) {
        ArrayNode basis = mapper.createArrayNode();
        for (Preference preference : preferences) {
            ObjectNode entry = basis.addObject();
            entry.put("type", preference.type());
            switch (preference.type()) {
                case TYPE_GPU_MODEL -> {
                    entry.put("value", preference.value());
                    entry.put("matched", matchesModel(candidate, preference.value()));
                }
                case TYPE_LOWEST_TOTAL_COST -> {
                    entry.put("totalCost", candidate.estimatedTotalCost());
                    entry.put("currency", candidate.currency());
                }
                default -> throw new IllegalStateException("未支持的偏好类型：" + preference.type());
            }
        }
        ObjectNode stable = basis.addObject();
        stable.put("type", TYPE_STABLE_ORDER);
        stable.put("offerId", candidate.offerId());
        return basis.toString();
    }

    private static String requireText(JsonNode value, String message) {
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw invalid(message);
        }
        return value.textValue();
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
