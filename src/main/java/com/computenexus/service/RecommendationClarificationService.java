package com.computenexus.service;

import com.computenexus.domain.ClarificationKind;
import com.computenexus.domain.ClarificationStatus;
import com.computenexus.domain.RecommendationClarification;
import com.computenexus.domain.RecommendationRequest;
import com.computenexus.mapper.RecommendationClarificationRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 追问记录的保存：把选型需求仍然缺少的关键信息落成待回答的追问。
 *
 * <p>追问按 {@link RecommendationRequest#missingKeyInputs()} 的顺序保存：先时长、后预算。
 * 同一需求的同一修订中，每种类型的追问只保存一条（库内唯一约束兜底），因此提交时保存的追问在回答后
 * 重新判断时沿用原记录，不会被重复提问，也不会覆盖已回答的内容。事务由调用方控制：
 * 追问与选型需求的状态在同一次请求里一起提交或一起回滚。
 */
@Service
public class RecommendationClarificationService {

    private final RecommendationClarificationRepository clarificationRepository;

    public RecommendationClarificationService(RecommendationClarificationRepository clarificationRepository) {
        this.clarificationRepository = clarificationRepository;
    }

    /**
     * 为尚未保存过的缺失项追加待回答的追问；缺失项都已有追问时不做任何写入。
     *
     * @param request    已保存的选型需求，须带编号
     * @param recordedAt 追问的记录时间，与本次请求使用同一时钟
     */
    public void ensureQuestions(RecommendationRequest request, Instant recordedAt) {
        List<ClarificationKind> missing = request.missingKeyInputs();
        if (missing.isEmpty()) {
            return;
        }
        Set<ClarificationKind> asked = new HashSet<>();
        for (RecommendationClarification clarification : findByRequestIdAndRevision(request.getId(), request.getRevision())) {
            asked.add(clarification.getQuestionKind());
        }
        for (ClarificationKind kind : missing) {
            if (!asked.contains(kind)) {
                clarificationRepository.insert(awaitingQuestion(request.getId(), kind, recordedAt), request.getRevision());
            }
        }
    }

    /**
     * 按选型需求读取追问，按提问顺序返回。
     */
    public List<RecommendationClarification> findByRequestIdAndRevision(long requestId, int revision) {
        return clarificationRepository.findByRequestIdAndRevision(requestId, revision);
    }

    private RecommendationClarification awaitingQuestion(long requestId, ClarificationKind kind, Instant recordedAt) {
        RecommendationClarification clarification = new RecommendationClarification();
        clarification.setRecommendationRequestId(requestId);
        clarification.setQuestionKind(kind);
        clarification.setQuestionContent(kind.getQuestionContent());
        clarification.setStatus(ClarificationStatus.AWAITING_ANSWER);
        clarification.setRecordedAt(recordedAt);
        return clarification;
    }
}
