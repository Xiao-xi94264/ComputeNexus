-- 01 校验选型需求的本人范围：建立选型需求的最小表结构，供本人按编号回查已保存的条件与状态。
-- 表名与字段沿用词汇表（选型需求 / 用户 / 需求内容 / 必须满足的条件 / 排序偏好 / 状态 /
-- 租用时长 / 预算金额 / 币种 / 记录时间），唯一约束按规格第 3 节只有编号唯一（主键）。
-- 本票只读取，写入接口与条件结构留给 02、03、06 票，因此：
--   * 必须满足的条件与排序偏好先用 JSON 文本保存，本票按写入时的结构原样返回，不做条件判定；
--   * 租用时长按小时保存（十进制），便于 02 票按小时单价估算预计总费用；
--   * 追问记录与推荐结果分表留给 04 与 02 票，本票不建。
-- 状态与记录时间都不设默认值：漏写状态或时间直接失败，避免出现无法回查的「半条」需求。
-- V1–V6 保持不变。

CREATE TABLE recommendation_request (
    id                      BIGINT         NOT NULL AUTO_INCREMENT,
    account_id              BIGINT         NOT NULL,
    content                 VARCHAR(2000)  NOT NULL,
    must_satisfy_conditions VARCHAR(2000)  NULL,
    sort_preferences        VARCHAR(1000)  NULL,
    status                  VARCHAR(32)    NOT NULL,
    rental_duration_hours   DECIMAL(10, 2) NULL,
    budget_amount           DECIMAL(12, 2) NULL,
    currency                VARCHAR(8)     NULL,
    recorded_at             TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_recommendation_request_account FOREIGN KEY (account_id) REFERENCES account (id),
    -- 规格第 2 节：用户输入预算时必须明确币种。预算与币种要么同时保存，要么同时为空，
    -- 避免后续写入留下无法判断是否符合预算的半条记录。
    CONSTRAINT ck_recommendation_request_budget_currency
        CHECK ((budget_amount IS NULL AND currency IS NULL)
            OR (budget_amount IS NOT NULL AND currency IS NOT NULL))
);
