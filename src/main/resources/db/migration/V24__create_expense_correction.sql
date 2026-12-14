-- 保留原结算数据，单独记录费用更正及其两级预算流水。
CREATE TABLE expense_correction (
    id                      BIGINT         NOT NULL AUTO_INCREMENT,
    expense_id              BIGINT         NOT NULL,
    operation_no            VARCHAR(64)    NOT NULL,
    confirmed_by_account_id BIGINT         NOT NULL,
    amount_before           DECIMAL(12, 2) NOT NULL,
    amount_after            DECIMAL(12, 2) NOT NULL,
    difference              DECIMAL(12, 2) NOT NULL,
    reason                  VARCHAR(500)   NOT NULL,
    recorded_at             TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_expense_correction_operation UNIQUE (expense_id, operation_no),
    CONSTRAINT fk_expense_correction_expense FOREIGN KEY (expense_id) REFERENCES expense (id),
    CONSTRAINT fk_expense_correction_confirmer FOREIGN KEY (confirmed_by_account_id) REFERENCES account (id)
);

ALTER TABLE budget_transaction ADD COLUMN expense_correction_id BIGINT NULL;
ALTER TABLE budget_transaction ADD CONSTRAINT fk_budget_transaction_expense_correction
    FOREIGN KEY (expense_correction_id) REFERENCES expense_correction (id);
