-- 05 基础身份与团队权限校验：管理员标记 + 团队成员关系。
-- 管理员标记落在 account.is_admin，默认 FALSE；是否管理员不改变团队负责人身份。
-- 团队成员关系用团队与账号外键，同一团队与账号组合唯一；只有 status = 'ACTIVE'（有效成员）通过成员校验。
-- 状态取值沿用词汇表：ACTIVE 有效成员、LEFT 已退出、REMOVED 已移除、ACCOUNT_DISABLED 账号已禁用。
-- V1–V3 保持不变；正式种子数据由 06 票写入。

ALTER TABLE account ADD COLUMN is_admin BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE team_member (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    team_id     BIGINT      NOT NULL,
    account_id  BIGINT      NOT NULL,
    status      VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_team_member_team_account UNIQUE (team_id, account_id),
    CONSTRAINT fk_team_member_team FOREIGN KEY (team_id) REFERENCES team (id),
    CONSTRAINT fk_team_member_account FOREIGN KEY (account_id) REFERENCES account (id)
);
