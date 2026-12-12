-- 01 校验费用登记的本人和负责人权限：建立费用登记与费用凭证的最小读取结构。
-- 表名与字段沿用词汇表（费用登记 / 算力申请 / 登记人 / 币种 / 实际费用 / 状态 / 记录时间；
-- 费用凭证 / 凭证链接 / 记录时间），唯一约束按规格第 3 节：费用登记编号唯一、
-- 算力申请唯一、同一费用登记与凭证链接的组合唯一。
--
-- 本票只读取，不写入任何记录，因此不建本票用不到的列与表：
--   * 确认人、确认时间、操作编号随 04「确认费用」票加列，本票不提前建；
--   * 退回原因随 03「退回并重提」票加列；
--   * 费用明细、费用更正记录分别留给 02、07 票，本票不建；
--   * 团队与项目归属由算力申请给出，本表不重复保存，避免两处归属漂移。
-- 本票之前的迁移止于 V11，因此本票使用 V12。

CREATE TABLE expense (
    id                   BIGINT         NOT NULL AUTO_INCREMENT,
    application_id       BIGINT         NOT NULL,
    registrar_account_id BIGINT         NOT NULL,
    currency             VARCHAR(8)     NOT NULL,
    actual_amount        DECIMAL(12, 2) NOT NULL,
    status               VARCHAR(32)    NOT NULL,
    recorded_at          TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    -- 每笔算力申请至多一份费用登记：规格第 3 节「算力申请唯一」，也是重复登记返回 EXPENSE_EXISTS 的依据。
    CONSTRAINT uk_expense_application UNIQUE (application_id),
    CONSTRAINT fk_expense_application FOREIGN KEY (application_id) REFERENCES compute_application (id),
    CONSTRAINT fk_expense_registrar FOREIGN KEY (registrar_account_id) REFERENCES account (id)
);

CREATE TABLE expense_evidence (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    expense_id   BIGINT        NOT NULL,
    evidence_url VARCHAR(1024) NOT NULL,
    recorded_at  TIMESTAMP     NOT NULL,
    PRIMARY KEY (id),
    -- 同一份费用登记下同一张凭证只保存一次。
    CONSTRAINT uk_expense_evidence_expense_url UNIQUE (expense_id, evidence_url),
    CONSTRAINT fk_expense_evidence_expense FOREIGN KEY (expense_id) REFERENCES expense (id)
);
