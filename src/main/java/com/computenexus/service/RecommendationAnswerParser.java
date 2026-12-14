package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.ClarificationKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 追问回答的校验：按追问类型判断回答内容的形状与取值，并给出要保存的回答。
 *
 * <p>回答内容不做自由文本解析，形状必须对应该项追问：租用时长是小时数值，
 * 预算是包含金额与币种的 JSON 对象。形状不符、取值不合保存要求（非正数、多余小数位、
 * 超出列宽、币种空白）一律 422 {@code INVALID_ANSWER}，不做猜测也不宽松放行——
 * 把「大概 10 小时」当成 10 会把估算依据变得不可核对。
 *
 * <p>保存的回答按本类重建的规范形式写入：预算只保留金额与币种，多余键不进入库内，
 * 读取时按该形式原样返回。
 */
@Service
public class RecommendationAnswerParser {

    private final ObjectMapper objectMapper;

    public RecommendationAnswerParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 校验一条回答。
     *
     * @param kind   被回答的追问类型
     * @param answer 回答内容
     * @throws BizException 回答内容缺失或与追问类型不匹配时返回 {@link ErrorCode#DEMAND_INVALID_ANSWER}
     */
    public AcceptedAnswer parse(ClarificationKind kind, JsonNode answer) {
        if (answer == null || answer.isNull()) {
            throw invalid("回答内容不能为空");
        }
        return switch (kind) {
            case RENTAL_DURATION -> durationAnswer(answer);
            case BUDGET -> budgetAnswer(answer);
        };
    }

    private AcceptedAnswer durationAnswer(JsonNode answer) {
        if (!answer.isNumber()) {
            throw invalid("租用时长的回答必须是小时数值");
        }
        BigDecimal hours = RecommendationInputRules.requireDuration(answer.decimalValue(),
                ErrorCode.DEMAND_INVALID_ANSWER);
        return new AcceptedAnswer(hours, null, null, hours.toPlainString());
    }

    private AcceptedAnswer budgetAnswer(JsonNode answer) {
        if (!answer.isObject()) {
            throw invalid("预算的回答必须是包含金额与币种的对象");
        }
        JsonNode amountNode = answer.path("amount");
        JsonNode currencyNode = answer.path("currency");
        if (!amountNode.isNumber()) {
            throw invalid("预算的回答必须包含数字金额 amount");
        }
        if (!currencyNode.isTextual()) {
            throw invalid("预算的回答必须包含文本币种 currency");
        }
        BigDecimal amount = RecommendationInputRules.requireBudgetAmount(amountNode.decimalValue(),
                ErrorCode.DEMAND_INVALID_ANSWER);
        String currency = RecommendationInputRules.requireCurrency(currencyNode.textValue(),
                ErrorCode.DEMAND_INVALID_ANSWER);
        ObjectNode stored = objectMapper.createObjectNode();
        stored.put("amount", amount);
        stored.put("currency", currency);
        return new AcceptedAnswer(null, amount, currency, stored.toString());
    }

    private BizException invalid(String message) {
        return new BizException(ErrorCode.DEMAND_INVALID_ANSWER, message);
    }

    /**
     * 已校验的回答：租用时长与预算两组值恰有一组非空（由追问类型决定），
     * {@code answerJson} 是写入库内并原样返回的规范形式。
     */
    public record AcceptedAnswer(BigDecimal rentalDurationHours, BigDecimal budgetAmount, String currency,
                                 String answerJson) {
    }
}
