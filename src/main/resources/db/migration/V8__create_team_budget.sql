-- 01 团队预算读取与维护门禁：本票查询所需的最小存储。
-- 只建团队预算一张表：团队唯一、币种固定、团队总预算与已确认支出/已占用预算。
-- 可用预算 = 团队总预算 - 已确认支出 - 已占用预算，读取时计算，不落冗余列。
-- 项目预算、预算流水、审批占用与结算写入分别属于后续票，本迁移不提前建表。
-- V7 预留给团队成员票；本票使用 V8，合并顺序为 V7 先于 V8。
-- 全新库直接按 V1–V6、V8 应用；若某个持久化库已先应用 V8，再补 V7 需开启 Flyway
-- outOfOrder 或重建库，因此合并时先合并 V7。

CREATE TABLE team_budget (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    team_id           BIGINT        NOT NULL,
    currency          VARCHAR(8)    NOT NULL,
    total_budget      DECIMAL(14, 2) NOT NULL,
    confirmed_expense DECIMAL(14, 2) NOT NULL DEFAULT 0,
    occupied_budget   DECIMAL(14, 2) NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_team_budget_team UNIQUE (team_id),
    CONSTRAINT fk_team_budget_team FOREIGN KEY (team_id) REFERENCES team (id)
);
