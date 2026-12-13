-- 05 批准算力申请并同时占用两级预算：建立预算流水表。
-- 表名与字段沿用词汇表（预算流水 / 操作编号 / 团队 / 项目 / 算力申请 / 预算对象 /
-- 变动类型 / 变动前 / 变动后 / 记录时间），唯一约束按规格第 3 节：
-- 编号唯一（主键）、操作编号与预算对象的组合唯一。
--
-- 一笔预算变动由同一操作编号关联团队与项目两条流水，两条的预算对象分别为 TEAM 与 PROJECT；
-- 变动类型取值（占用、释放、结算、更正）沿用规格第 2 节的预算动作，本票只写入 OCCUPY。
-- 费用登记与费用更正关联列留给费用登记规格的票追加，本票不提前建。
-- 金额列宽与两级预算表一致（DECIMAL(14, 2)），变动前后都按该精度保存，便于逐笔复核。

CREATE TABLE budget_transaction (
    id                     BIGINT         NOT NULL AUTO_INCREMENT,
    operation_no           VARCHAR(64)    NOT NULL,
    team_id                BIGINT         NOT NULL,
    project_id             BIGINT         NOT NULL,
    compute_application_id BIGINT         NULL,
    budget_object          VARCHAR(16)    NOT NULL,
    change_type            VARCHAR(32)    NOT NULL,
    amount_before          DECIMAL(14, 2) NOT NULL,
    amount_after           DECIMAL(14, 2) NOT NULL,
    recorded_at            TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_budget_transaction_operation_object UNIQUE (operation_no, budget_object),
    CONSTRAINT fk_budget_transaction_team FOREIGN KEY (team_id) REFERENCES team (id),
    CONSTRAINT fk_budget_transaction_project FOREIGN KEY (project_id) REFERENCES project (id),
    CONSTRAINT fk_budget_transaction_application FOREIGN KEY (compute_application_id)
        REFERENCES compute_application (id)
);

-- 预算流水查询按团队与记录时间翻页；按申请回查一次变动的两条流水。
CREATE INDEX idx_budget_transaction_team_recorded ON budget_transaction (team_id, recorded_at DESC, id DESC);
CREATE INDEX idx_budget_transaction_application ON budget_transaction (compute_application_id);
