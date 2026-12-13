package com.computenexus.service;

import com.computenexus.common.BizException;
import com.computenexus.common.ErrorCode;
import com.computenexus.common.ExpenseAmountRules;
import com.computenexus.dto.ExpenseEvidenceRequest;
import com.computenexus.dto.ExpenseItemRequest;
import com.computenexus.dto.ExpenseSubmissionRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 费用登记入参的解析与校验：费用明细与凭证链接。
 *
 * <p>登记、退回后重提共用同一套口径，避免两处各写一份后漂移（与
 * {@link ApplicationRequestParser}、{@link ApplicationProposalAssembler} 的职责划分一致）。
 *
 * <p>失败口径按规格复核清单：金额问题返回 422 {@code INVALID_AMOUNT}；
 * 明细缺失、名称空白或过长、凭证链接空白、过长或重复属结构性输入问题，返回
 * 400 {@code INVALID_INPUT}。同一凭证链接在本次提交内重复出现按拒绝处理，不静默丢弃，
 * 以免响应中的凭证数与请求不一致。
 */
@Service
public class ExpenseRequestParser {

    private static final String ITEMS_REQUIRED_MESSAGE = "至少需要一项费用明细";

    private static final String ITEM_NAME_REQUIRED_MESSAGE = "费用明细名称不能为空";

    private static final String ITEM_NAME_TOO_LONG_MESSAGE = "费用明细名称过长";

    private static final String EVIDENCE_URL_REQUIRED_MESSAGE = "凭证链接不能为空";

    private static final String EVIDENCE_URL_TOO_LONG_MESSAGE = "凭证链接过长";

    private static final String DUPLICATE_EVIDENCE_MESSAGE = "同一凭证链接不能重复提交";

    private static final String AMOUNT_LABEL = "费用明细金额";

    /** 与 {@code expense_item.name} 的列宽一致。 */
    private static final int ITEM_NAME_MAX_LENGTH = 128;

    /** 与 {@code expense_evidence.evidence_url} 的列宽一致。 */
    private static final int EVIDENCE_URL_MAX_LENGTH = 1024;

    /**
     * 解析费用明细：至少一项，名称去空白后不得为空，金额按费用金额口径校验。
     *
     * @throws BizException 明细缺失或名称为空、过长返回 {@link ErrorCode#INVALID_INPUT}；
     *                      金额缺失、非数字、不大于 0、超过两位小数或超出列宽返回 {@link ErrorCode#INVALID_AMOUNT}
     */
    public List<ExpenseItemInput> parseItems(ExpenseSubmissionRequest request) {
        List<ExpenseItemRequest> rawItems = request == null ? null : request.getItems();
        if (rawItems == null || rawItems.isEmpty()) {
            throw invalidInput(ITEMS_REQUIRED_MESSAGE);
        }
        List<ExpenseItemInput> items = new ArrayList<>(rawItems.size());
        for (ExpenseItemRequest raw : rawItems) {
            if (raw == null) {
                throw invalidInput(ITEMS_REQUIRED_MESSAGE);
            }
            String name = requireText(raw.getName(), ITEM_NAME_MAX_LENGTH,
                    ITEM_NAME_REQUIRED_MESSAGE, ITEM_NAME_TOO_LONG_MESSAGE);
            items.add(new ExpenseItemInput(name, ExpenseAmountRules.parsePositive(raw.getAmount(), AMOUNT_LABEL)));
        }
        return items;
    }

    /**
     * 解析凭证链接：可为零张（确认时才有最低凭证数要求，由确认票校验），
     * 同一链接不得在本次提交内重复，返回顺序与提交顺序一致。
     *
     * @throws BizException 链接为空、过长或重复返回 {@link ErrorCode#INVALID_INPUT}
     */
    public List<String> parseEvidenceUrls(ExpenseSubmissionRequest request) {
        List<ExpenseEvidenceRequest> rawEvidences = request == null ? null : request.getEvidences();
        Set<String> urls = new LinkedHashSet<>();
        if (rawEvidences == null) {
            return List.of();
        }
        for (ExpenseEvidenceRequest raw : rawEvidences) {
            if (raw == null) {
                throw invalidInput(EVIDENCE_URL_REQUIRED_MESSAGE);
            }
            String url = requireText(raw.getEvidenceUrl(), EVIDENCE_URL_MAX_LENGTH,
                    EVIDENCE_URL_REQUIRED_MESSAGE, EVIDENCE_URL_TOO_LONG_MESSAGE);
            if (!urls.add(url)) {
                throw invalidInput(DUPLICATE_EVIDENCE_MESSAGE);
            }
        }
        return new ArrayList<>(urls);
    }

    private String requireText(String raw, int maxLength, String blankMessage, String tooLongMessage) {
        String value = raw == null ? null : raw.trim();
        if (value == null || value.isEmpty()) {
            throw invalidInput(blankMessage);
        }
        if (value.length() > maxLength) {
            throw invalidInput(tooLongMessage);
        }
        return value;
    }

    private BizException invalidInput(String message) {
        return new BizException(ErrorCode.INVALID_INPUT, message);
    }
}
