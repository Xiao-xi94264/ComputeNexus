package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ClockProvider;
import com.computenexus.common.ErrorCode;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.domain.RecommendationRequestStatus;
import com.computenexus.dto.RecommendationRequestDetail;
import com.computenexus.mapper.RecommendationConstraintChangeRepository;
import com.computenexus.mapper.RecommendationRequestRepository;
import com.computenexus.mapper.RecommendationRequestWriteRepository;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Objects;

@Service
public class RecommendationConstraintChangeService {

    private static final ErrorCode INVALID_CONDITION = ErrorCode.DEMAND_INVALID_CONDITION;

    private final RecommendationRequestRepository requestRepository;
    private final RecommendationRequestWriteRepository requestWriteRepository;
    private final RecommendationConstraintChangeRepository changeRepository;
    private final RecommendationReevaluationService reevaluationService;
    private final RecommendationRequestQueryService queryService;
    private final ClockProvider clockProvider;
    private final ObjectMapper objectMapper;
    private final ObjectReader changeReader;

    public RecommendationConstraintChangeService(RecommendationRequestRepository requestRepository,
                                                 RecommendationRequestWriteRepository requestWriteRepository,
                                                 RecommendationConstraintChangeRepository changeRepository,
                                                 RecommendationReevaluationService reevaluationService,
                                                 RecommendationRequestQueryService queryService,
                                                 ClockProvider clockProvider, ObjectMapper objectMapper) {
        this.requestRepository = requestRepository;
        this.requestWriteRepository = requestWriteRepository;
        this.changeRepository = changeRepository;
        this.reevaluationService = reevaluationService;
        this.queryService = queryService;
        this.clockProvider = clockProvider;
        this.objectMapper = objectMapper;
        this.changeReader = objectMapper.reader()
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @Transactional
    public RecommendationRequestDetail confirm(String requestId, byte[] body, long accountId) {
        long id = RecommendationRequestIds.requireVisible(requestId);
        RecommendationRequest request = requestRepository.findOwnForUpdate(id, accountId)
                .orElseThrow(RecommendationRequestIds::demandNotFound);
        if (request.getStatus() != RecommendationRequestStatus.NO_MATCH) {
            throw new BizException(ErrorCode.DEMAND_INVALID_TRANSITION, "只有无匹配方案的选型需求可以调整条件");
        }

        JsonNode changes = confirmedChanges(body);
        applyChanges(request, changes);

        var now = clockProvider.now();
        changeRepository.record(id, changes.toString(), now);
        request.setRevision(request.getRevision() + 1);
        reevaluationService.reevaluate(request, now);
        requestWriteRepository.updateInputAndStatus(request);
        return queryService.getOwnRequest(requestId, accountId);
    }

    private JsonNode confirmedChanges(byte[] body) {
        JsonNode payload;
        try {
            payload = body == null ? null : changeReader.readTree(body);
        } catch (IOException e) {
            throw invalid("条件变更必须为合法 JSON，字段不能重复");
        }
        if (payload == null || !payload.isObject() || payload.size() != 2
                || !payload.path("confirmed").isBoolean() || !payload.path("confirmed").booleanValue()) {
            throw invalid("请通过 confirmed: true 明确确认条件变更");
        }
        JsonNode changes = payload.path("changes");
        if (!changes.isObject() || changes.isEmpty()) {
            throw invalid("changes 必须包含一项或多项明确确认的条件");
        }
        return changes;
    }

    private void applyChanges(RecommendationRequest request, JsonNode changes) {
        BigDecimal previousDuration = request.getRentalDurationHours();
        BigDecimal previousBudget = request.getBudgetAmount();
        String previousCurrency = request.getCurrency();
        ObjectNode conditionChanges = objectMapper.createObjectNode();
        changes.fields().forEachRemaining(field -> {
            String name = field.getKey();
            JsonNode value = field.getValue();
            switch (name) {
                case "rentalDurationHours" -> request.setRentalDurationHours(value.isNull() ? null
                        : RecommendationInputRules.requireDuration(requireNumber(name, value), INVALID_CONDITION));
                case "budgetAmount" -> request.setBudgetAmount(requireBudget(value));
                case "currency" -> request.setCurrency(requireCurrency(value));
                default -> {
                    if (value.isNull() && !name.equals("minGpuMemoryGb")) {
                        throw invalid("条件 " + name + " 必须提供有效新值");
                    }
                    conditionChanges.set(name, value);
                }
            }
        });
        boolean conditionsChanged = !conditionChanges.isEmpty() && mergeConditions(request, conditionChanges);
        if (!conditionsChanged && sameAmount(previousDuration, request.getRentalDurationHours())
                && sameAmount(previousBudget, request.getBudgetAmount())
                && Objects.equals(previousCurrency, request.getCurrency())) {
            throw invalid("至少一项条件的新值必须与当前值不同");
        }
    }

    private boolean mergeConditions(RecommendationRequest request, ObjectNode conditionChanges) {
        JsonNode saved = RecommendationStoredJson.read(objectMapper, request.getMustSatisfyConditions(),
                request.getId(), "必须满足的条件");
        ObjectNode previous = saved == null || saved.isNull() ? objectMapper.createObjectNode() : (ObjectNode) saved;
        ObjectNode merged = previous.deepCopy();
        conditionChanges.fields().forEachRemaining(field -> {
            String name = field.getKey();
            JsonNode value = field.getValue();
            JsonNode original = previous.path(name);
            if (value.isNull()) {
                if (!original.isNull()) {
                    merged.remove(name);
                }
            } else if (!(value.isNumber() && original.isNumber()
                    && sameAmount(value.decimalValue(), original.decimalValue()))) {
                merged.set(name, value);
            }
        });
        try {
            RecommendationConditions.parse(conditionChanges);
        } catch (BizException e) {
            throw invalid(e.getMessage());
        }
        if (merged.equals(previous)) {
            return false;
        }
        String conditions = merged.toString();
        if (conditions.length() > RecommendationConditions.MAX_JSON_LENGTH) {
            throw invalid("必须满足的条件超出可保存范围");
        }
        request.setMustSatisfyConditions(conditions);
        return true;
    }

    private static boolean sameAmount(BigDecimal left, BigDecimal right) {
        return left == null || right == null ? left == right : left.compareTo(right) == 0;
    }

    private BigDecimal requireBudget(JsonNode value) {
        BigDecimal amount = requireNumber("budgetAmount", value);
        if (amount.scale() > 2) {
            throw invalid("预算金额最多保留两位小数");
        }
        return RecommendationInputRules.requireBudgetAmount(amount, INVALID_CONDITION);
    }

    private String requireCurrency(JsonNode value) {
        String currency = RecommendationInputRules.requireCurrency(value.textValue(), INVALID_CONDITION);
        if (currency.length() > 8) {
            throw invalid("预算币种超出可保存范围");
        }
        return currency;
    }

    private BigDecimal requireNumber(String name, JsonNode value) {
        if (!value.isNumber()) {
            throw invalid(name + " 必须是数值");
        }
        return value.decimalValue();
    }

    private BizException invalid(String message) {
        return new BizException(INVALID_CONDITION, message);
    }
}
