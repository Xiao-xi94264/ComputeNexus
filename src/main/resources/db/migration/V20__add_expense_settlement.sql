-- 04 确认费用并同步结算预算：费用登记追加结算信息，预算流水追加费用登记关联。
-- 规格第 3 节：费用登记保存确认人、操作编号与记录时间，结算操作编号唯一。
--   * confirmed_by_account_id：确认人，只来自会话，落库供租借记录与更正回查；
--   * operation_no：本次结算的操作编号，由负责人随确认请求给出，唯一约束防止同一操作重复入账，
--     也是「同一操作编号重放原结果」的定位依据；
--   * confirmed_at：确认时间，与两条结算流水共用同一时刻；
--   * released_amount：结算时固化的释放差额。批准额度可能因追加预算审批变化，重放必须返回
--     结算时的原值而不是按当前额度重算。
-- 规格第 3 节把「费用登记」列为预算流水的关键字段，V16 建表时注明由费用登记规格的票追加：
--   * expense_id：触发的费用登记，占用流水为空，结算与更正流水有值，供租借记录与更正回查。
-- 本票之前的迁移止于 V18；本票按排期使用预留的 V20，不占用 V19。

ALTER TABLE expense ADD COLUMN confirmed_by_account_id BIGINT NULL;
ALTER TABLE expense ADD COLUMN operation_no VARCHAR(64) NULL;
ALTER TABLE expense ADD COLUMN confirmed_at TIMESTAMP NULL;
ALTER TABLE expense ADD COLUMN released_amount DECIMAL(12, 2) NULL;

-- 结算操作编号唯一：同一操作只入账一次，重复结算由数据库兜底。
ALTER TABLE expense ADD CONSTRAINT uk_expense_operation UNIQUE (operation_no);
ALTER TABLE expense ADD CONSTRAINT fk_expense_confirmer FOREIGN KEY (confirmed_by_account_id) REFERENCES account (id);

ALTER TABLE budget_transaction ADD COLUMN expense_id BIGINT NULL;
ALTER TABLE budget_transaction ADD CONSTRAINT fk_budget_transaction_expense
    FOREIGN KEY (expense_id) REFERENCES expense (id);

-- 按费用登记回查本次结算写入的两条流水。
CREATE INDEX idx_budget_transaction_expense ON budget_transaction (expense_id);
