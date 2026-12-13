-- 02 按必须满足的条件筛选：建立推荐结果表，保存一次筛选产生的候选、所用报价与费用。
-- 表名与字段沿用词汇表（推荐结果 / 选型需求 / 算力租赁方案 / 参考报价 / 状态 /
-- 未满足的条件 / 待确认项 / 排序依据 / 假设 / 记录时间），唯一约束按规格第 3 节只有编号唯一（主键）。
-- 迁移编号预留：与并行 8-2 错开，V17 留给 8-2，本票占用 V18。
--   * 一次筛选结果按方案与报价各一行：同一需求下同一方案、同一报价只保存一次，
--     避免重复调用产生重复候选（组合唯一约束）；
--   * 预计总费用与币种随行保存：报价到期后回查仍能看到本次筛选依据，不必重算；
--   * 未满足的条件、待确认项、排序依据与假设本票不写入（留空），
--     由 03、05 票在无匹配方案与备选解释上写入；
--   * 状态取词汇表「有匹配方案」的推荐结果行，备选行由 05 票补充；
--   * 记录时间不设默认值：漏写直接失败，避免出现无法回查的「半条」结果。
-- V1–V17 保持不变。

CREATE TABLE recommendation_result (
    id                        BIGINT        NOT NULL AUTO_INCREMENT,
    recommendation_request_id BIGINT        NOT NULL,
    offer_id                  BIGINT        NOT NULL,
    quote_id                  BIGINT        NOT NULL,
    estimated_total_cost      DECIMAL(12, 2) NOT NULL,
    currency                  VARCHAR(8)    NOT NULL,
    status                    VARCHAR(32)   NOT NULL,
    unmet_conditions          VARCHAR(2000) NULL,
    pending_items             VARCHAR(1000) NULL,
    sort_basis                VARCHAR(1000) NULL,
    assumptions               VARCHAR(1000) NULL,
    recorded_at               TIMESTAMP     NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_recommendation_result_request_offer_quote
        UNIQUE (recommendation_request_id, offer_id, quote_id),
    CONSTRAINT fk_recommendation_result_request FOREIGN KEY (recommendation_request_id)
        REFERENCES recommendation_request (id),
    CONSTRAINT fk_recommendation_result_offer FOREIGN KEY (offer_id) REFERENCES offer (id),
    CONSTRAINT fk_recommendation_result_quote FOREIGN KEY (quote_id) REFERENCES reference_quote (id)
);

-- 本人回查按选型需求编号读取本次筛选结果，加索引避免每次全表扫描。
CREATE INDEX idx_recommendation_result_request ON recommendation_result (recommendation_request_id);
