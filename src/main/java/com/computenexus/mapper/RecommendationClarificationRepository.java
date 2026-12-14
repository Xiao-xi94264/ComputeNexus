package com.computenexus.mapper;

import com.computenexus.domain.ClarificationKind;
import com.computenexus.domain.ClarificationStatus;
import com.computenexus.domain.RecommendationClarification;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 追问记录仓储：追加追问、按选型需求读取、按一次条件更新保存回答。
 *
 * <p>回答只写一次：{@link #recordAnswer} 的条件是状态仍为「待回答」，因此并发重复回答时
 * 只有一次能写入，另一次得到 0 行受影响，由服务层按状态冲突处理。已有回答不会被覆盖，
 * 也不会被删除。读取按编号升序，与追问的提问顺序（先时长、后预算）一致。
 */
@Component
public class RecommendationClarificationRepository {

    private static final String INSERT = """
            INSERT INTO recommendation_clarification
                (recommendation_request_id, revision, question_kind, question_content, answer_content,
                 status, recorded_at, answered_at)
            VALUES
                (:requestId, :revision, :questionKind, :questionContent, :answerContent,
                 :status, :recordedAt, :answeredAt)
            """;

    private static final String SELECT_BY_REQUEST = """
            SELECT id, recommendation_request_id, question_kind, question_content, answer_content,
                   status, recorded_at, answered_at
            FROM recommendation_clarification
            WHERE recommendation_request_id = :requestId AND revision = :revision
            ORDER BY id
            """;

    private static final String SELECT_BY_ID_AND_REQUEST = """
            SELECT id, recommendation_request_id, question_kind, question_content, answer_content,
                   status, recorded_at, answered_at
            FROM recommendation_clarification
            WHERE id = :id AND recommendation_request_id = :requestId AND revision = :revision
            """;

    private static final String RECORD_ANSWER = """
            UPDATE recommendation_clarification
            SET answer_content = :answerContent, status = :answeredStatus, answered_at = :answeredAt
            WHERE id = :id AND status = :awaitingStatus
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RecommendationClarificationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 追加一条待回答的追问并返回自增编号。
     */
    public long insert(RecommendationClarification clarification, int revision) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("requestId", clarification.getRecommendationRequestId())
                .addValue("revision", revision)
                .addValue("questionKind", clarification.getQuestionKind().name())
                .addValue("questionContent", clarification.getQuestionContent())
                .addValue("answerContent", clarification.getAnswerContent())
                .addValue("status", clarification.getStatus().name())
                .addValue("recordedAt", Timestamp.from(clarification.getRecordedAt()))
                .addValue("answeredAt", toTimestamp(clarification.getAnsweredAt()));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(INSERT, params, keyHolder, new String[]{"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "新建追问记录应返回自增编号").longValue();
    }

    /**
     * 按选型需求读取追问，按编号升序。
     */
    public List<RecommendationClarification> findByRequestIdAndRevision(long requestId, int revision) {
        var params = new MapSqlParameterSource("requestId", requestId).addValue("revision", revision);
        return jdbcTemplate.query(SELECT_BY_REQUEST, params, this::mapClarification);
    }

    /**
     * 按编号与所属选型需求读取一条追问；不属于该需求时与编号不存在一样返回空。
     */
    public Optional<RecommendationClarification> findByIdAndRequestIdAndRevision(
            long id, long requestId, int revision) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("requestId", requestId)
                .addValue("revision", revision);
        return jdbcTemplate.query(SELECT_BY_ID_AND_REQUEST, params, this::mapClarification)
                .stream()
                .findFirst();
    }

    /**
     * 保存一次有效回答：仅当追问仍待回答时写入。
     *
     * @return 实际写入的行数；0 表示该追问已被回答，本次回答不写入
     */
    public int recordAnswer(long clarificationId, String answerContent, Instant answeredAt) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", clarificationId)
                .addValue("answerContent", answerContent)
                .addValue("answeredStatus", ClarificationStatus.ANSWERED.name())
                .addValue("awaitingStatus", ClarificationStatus.AWAITING_ANSWER.name())
                .addValue("answeredAt", Timestamp.from(answeredAt));
        return jdbcTemplate.update(RECORD_ANSWER, params);
    }

    private RecommendationClarification mapClarification(ResultSet rs, int rowNum) throws SQLException {
        RecommendationClarification clarification = new RecommendationClarification();
        clarification.setId(rs.getLong("id"));
        clarification.setRecommendationRequestId(rs.getLong("recommendation_request_id"));
        clarification.setQuestionKind(ClarificationKind.valueOf(rs.getString("question_kind")));
        clarification.setQuestionContent(rs.getString("question_content"));
        clarification.setAnswerContent(rs.getString("answer_content"));
        clarification.setStatus(ClarificationStatus.valueOf(rs.getString("status")));
        clarification.setRecordedAt(toInstant(rs.getTimestamp("recorded_at")));
        clarification.setAnsweredAt(toInstant(rs.getTimestamp("answered_at")));
        return clarification;
    }

    private static Timestamp toTimestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant toInstant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
