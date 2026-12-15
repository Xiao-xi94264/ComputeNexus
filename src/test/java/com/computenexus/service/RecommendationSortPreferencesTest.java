package com.computenexus.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 03 票排序组件的口径单元测试：验证比较器在候选层面逐项比较的规则。
 *
 * <p>HTTP 层（{@code SortPreferenceOrderTest}）因 02 票预算资格已强制全部候选同币种，
 * 无法直接构造异币种并列候选；本类直接驱动比较器，验证费用偏好对异币种候选
 * 不做任何金额直接比价（词汇表「可比范围」与规格第 2 节「涉及费用的偏好在同币种内
 * 排序」的防御口径），也不做汇率换算。
 */
class RecommendationSortPreferencesTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void costPreferenceNeverComparesCandidatesAcrossCurrencies() throws Exception {
        RecommendationSortPreferences preferences = RecommendationSortPreferences.parse(
                mapper.readTree("[{\"type\":\"LOWEST_TOTAL_COST\"}]"));

        // 非人民币 4.00 名义金额远低于人民币 200.00，但异币种不做直接比价：
        // 两条候选费用偏好无法区分，同序位按方案编号升序稳定排列。
        List<RecommendationSortPreferences.Candidate> candidates = new ArrayList<>(List.of(
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4090",
                        new BigDecimal("200.00"), "CNY", 1L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4080",
                        new BigDecimal("4.00"), "HKD", 2L)));
        candidates.sort(preferences.comparator());

        assertThat(candidates).extracting(RecommendationSortPreferences.Candidate::offerId)
                .containsExactly(1L, 2L);
    }

    @Test
    void costPreferenceComparesSameCurrencyAscendingWithOfferIdTieBreak() throws Exception {
        RecommendationSortPreferences preferences = RecommendationSortPreferences.parse(
                mapper.readTree("[{\"type\":\"LOWEST_TOTAL_COST\"}]"));

        List<RecommendationSortPreferences.Candidate> candidates = new ArrayList<>(List.of(
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4090",
                        new BigDecimal("230.00"), "CNY", 3L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4080",
                        new BigDecimal("200.00"), "CNY", 8L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4080",
                        new BigDecimal("200.00"), "CNY", 5L)));
        candidates.sort(preferences.comparator());

        assertThat(candidates).extracting(RecommendationSortPreferences.Candidate::offerId)
                .containsExactly(5L, 8L, 3L);
    }

    @Test
    void gpuModelPreferenceGroupsExactMatchesBeforeOthersWithCostInsideGroups() throws Exception {
        RecommendationSortPreferences preferences = RecommendationSortPreferences.parse(
                mapper.readTree("""
                        [{"type":"GPU_MODEL","value":"NVIDIA RTX 4090"},{"type":"LOWEST_TOTAL_COST"}]"""));

        List<RecommendationSortPreferences.Candidate> candidates = new ArrayList<>(List.of(
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4090 D",
                        new BigDecimal("200.00"), "CNY", 4L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4090",
                        new BigDecimal("230.00"), "CNY", 7L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4090",
                        new BigDecimal("220.00"), "CNY", 2L),
                new RecommendationSortPreferences.Candidate("NVIDIA RTX 4080",
                        new BigDecimal("200.00"), "CNY", 9L)));
        candidates.sort(preferences.comparator());

        assertThat(candidates).extracting(RecommendationSortPreferences.Candidate::offerId)
                .containsExactly(2L, 7L, 4L, 9L);
    }
}
