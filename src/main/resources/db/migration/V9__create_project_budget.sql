-- 03 项目上限配置与查询：建立项目预算表。
-- 项目上限按项目与团队各一条，上限与该项目已确认支出、已占用预算分开保存；
-- 项目剩余额度 = 项目上限 - 已确认支出 - 已占用预算，读取时计算，不落冗余列。
-- 各项目共享团队总预算，因此本表不保存团队总额，也不限制项目上限合计。
-- 项目预算不保存币种：所属项目的金额与团队共用同一币种（见团队预算表）。
-- 历史项目（V5 之前写入）team_id 为空，本表外键要求项目与团队都存在。

CREATE TABLE project_budget (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    team_id           BIGINT        NOT NULL,
    project_id        BIGINT        NOT NULL,
    project_limit     DECIMAL(14, 2) NOT NULL,
    confirmed_expense DECIMAL(14, 2) NOT NULL DEFAULT 0,
    occupied_budget   DECIMAL(14, 2) NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_project_budget_team_project UNIQUE (team_id, project_id),
    CONSTRAINT fk_project_budget_team FOREIGN KEY (team_id) REFERENCES team (id),
    CONSTRAINT fk_project_budget_project FOREIGN KEY (project_id) REFERENCES project (id)
);
