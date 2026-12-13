-- 02 登记一笔实际费用并保留申请占用：建立费用明细表。
-- 表名与字段取费用登记规格第 3 节与词汇表用词（费用明细 / 费用登记 / 名称 / 金额），
-- 唯一约束按规格第 3 节：费用明细只有编号唯一（主键），不限制同一登记下的名称重复——
-- 凭证侧才按「同一登记与链接」去重。
--
-- 金额列宽与费用登记的实际费用一致（DECIMAL(12, 2)），逐项金额与合计可按同一精度复核。
-- 本票之前的迁移止于 V16（费用登记与费用凭证在 V12，预算流水 V16），因此本票使用 V17。
-- 费用登记表的确认人、原因与操作编号仍留给 03、04 票追加，本票不提前建列。

CREATE TABLE expense_item (
    id         BIGINT         NOT NULL AUTO_INCREMENT,
    expense_id BIGINT         NOT NULL,
    name       VARCHAR(128)   NOT NULL,
    amount     DECIMAL(12, 2) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_expense_item_expense FOREIGN KEY (expense_id) REFERENCES expense (id)
);

-- 读取与重提按费用登记展开明细，并按写入顺序（编号升序）稳定返回。
CREATE INDEX idx_expense_item_expense ON expense_item (expense_id, id);
