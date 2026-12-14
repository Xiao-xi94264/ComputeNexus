-- 按修订序号保留每次筛选结果和追问，迁移前的记录归入首次提交。
ALTER TABLE recommendation_request ADD COLUMN revision INT DEFAULT 0 NOT NULL;
ALTER TABLE recommendation_result ADD COLUMN revision INT DEFAULT 0 NOT NULL;
ALTER TABLE recommendation_clarification ADD COLUMN revision INT DEFAULT 0 NOT NULL;

ALTER TABLE recommendation_result DROP CONSTRAINT uk_recommendation_result_request_offer_quote;
ALTER TABLE recommendation_result ADD CONSTRAINT uk_recommendation_result_revision_offer_quote
    UNIQUE (recommendation_request_id, revision, offer_id, quote_id);
ALTER TABLE recommendation_clarification DROP CONSTRAINT uk_recommendation_clarification_request_kind;
ALTER TABLE recommendation_clarification ADD CONSTRAINT uk_recommendation_clarification_revision_kind
    UNIQUE (recommendation_request_id, revision, question_kind);

-- 旧结果此前只展示目录中的配置，迁移时把可见的配置固化下来。
ALTER TABLE recommendation_result ADD COLUMN gpu_model_name VARCHAR(255);
ALTER TABLE recommendation_result ADD COLUMN gpu_count INT;
ALTER TABLE recommendation_result ADD COLUMN configuration VARCHAR(500);
UPDATE recommendation_result AS r
SET gpu_model_name = (SELECT g.name FROM offer o JOIN gpu_model g ON g.id = o.gpu_model_id WHERE o.id = r.offer_id),
    gpu_count = (SELECT o.gpu_count FROM offer o WHERE o.id = r.offer_id),
    configuration = (SELECT o.configuration FROM offer o WHERE o.id = r.offer_id);
ALTER TABLE recommendation_result ALTER COLUMN gpu_model_name SET NOT NULL;
ALTER TABLE recommendation_result ALTER COLUMN gpu_count SET NOT NULL;
ALTER TABLE recommendation_result ALTER COLUMN configuration SET NOT NULL;

CREATE TABLE recommendation_constraint_change (
    recommendation_request_id BIGINT        NOT NULL,
    previous_revision        INT           NOT NULL,
    must_satisfy_conditions   VARCHAR(2000) NULL,
    rental_duration_hours     DECIMAL(10,2) NULL,
    budget_amount             DECIMAL(12,2) NULL,
    currency                  VARCHAR(8)    NULL,
    confirmed_changes         TEXT          NOT NULL,
    recorded_at               TIMESTAMP     NOT NULL,
    PRIMARY KEY (recommendation_request_id, previous_revision),
    CONSTRAINT fk_recommendation_constraint_change_request FOREIGN KEY (recommendation_request_id)
        REFERENCES recommendation_request (id) ON DELETE CASCADE
);
