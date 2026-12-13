-- 首次重提前，原登记人即当前登记人。重提改写登记人时保留此前的账号。
ALTER TABLE expense ADD COLUMN original_registrar_account_id BIGINT;
ALTER TABLE expense ADD CONSTRAINT fk_expense_original_registrar
    FOREIGN KEY (original_registrar_account_id) REFERENCES account (id);
