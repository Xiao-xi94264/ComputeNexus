-- 04 初始化团队并建立负责人身份：团队表 + 负责人账号外键。
-- 编号沿用自增主键 id，与 account 一致；只对编号（主键）设唯一约束。
-- 团队负责人是团队范围内的身份，落在 team.owner_account_id，不在 account 上增加全局「团队负责人」标记。
-- 按规格不限制团队名称重复，也不限制一个账号负责多个团队。
-- simulated_business_data 标记模拟业务数据；种子数据由 06 票写入，本票初始化的团队为 FALSE。

CREATE TABLE team (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    name                    VARCHAR(255) NOT NULL,
    owner_account_id        BIGINT       NOT NULL,
    simulated_business_data BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT fk_team_owner_account FOREIGN KEY (owner_account_id) REFERENCES account (id)
);
