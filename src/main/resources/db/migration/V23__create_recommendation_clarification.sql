-- 04 追问影响选型的关键信息：建立追问记录表，保存一次追问及其回答。
-- 表名与字段沿用词汇表（追问记录 / 选型需求 / 追问类型 / 追问内容 / 回答内容 / 状态 /
-- 记录时间）。追问编号唯一由主键保证。
-- 迁移编号：V23 为本票编号，V1–V22 保持不变。
--   * 一个需求的一类关键信息只保存一条追问：唯一约束（选型需求, 追问类型）让重新判断时
--     不会重复追问；回答只写一次（仓储按「待回答」条件更新），因此一个追问编号至多
--     保存一次有效回答；
--   * 状态不设默认值：漏写直接失败；回答内容与回答时间必须与状态一致，避免出现
--     「已回答却没有回答内容」或「待回答却已有回答」的半条追问；
--   * 回答内容按 JSON 文本保存（租用时长是数值，预算是金额与币种的 JSON 对象），
--     与必须满足的条件、排序偏好的保存方式一致，读取时还原结构；
--   * 记录时间不设默认值：漏写直接失败，避免出现无法回查的「半条」追问。

CREATE TABLE recommendation_clarification (
    id                        BIGINT       NOT NULL AUTO_INCREMENT,
    recommendation_request_id BIGINT       NOT NULL,
    question_kind             VARCHAR(32)  NOT NULL,
    question_content          VARCHAR(500) NOT NULL,
    answer_content            VARCHAR(500) NULL,
    status                    VARCHAR(32)  NOT NULL,
    recorded_at               TIMESTAMP    NOT NULL,
    answered_at               TIMESTAMP    NULL,
    PRIMARY KEY (id),
    -- 本人回查按需求编号读取追问；本约束的索引同时支持该前缀查询，故不再单建索引。
    CONSTRAINT uk_recommendation_clarification_request_kind
        UNIQUE (recommendation_request_id, question_kind),
    CONSTRAINT fk_recommendation_clarification_request FOREIGN KEY (recommendation_request_id)
        REFERENCES recommendation_request (id),
    CONSTRAINT ck_recommendation_clarification_answer
        CHECK ((status = 'AWAITING_ANSWER' AND answer_content IS NULL AND answered_at IS NULL)
            OR (status = 'ANSWERED' AND answer_content IS NOT NULL AND answered_at IS NOT NULL))
);
