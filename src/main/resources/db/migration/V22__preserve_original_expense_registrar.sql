-- 退回原因在重提后仍保留。没有退回原因的旧登记可用现有登记人回填。
-- 已退回的旧登记可能在升级前重提过，原登记人留空。
ALTER TABLE expense ADD COLUMN original_registrar_account_id BIGINT;
ALTER TABLE expense ADD CONSTRAINT fk_expense_original_registrar
    FOREIGN KEY (original_registrar_account_id) REFERENCES account (id);

UPDATE expense
SET original_registrar_account_id = registrar_account_id
WHERE return_reason IS NULL;
