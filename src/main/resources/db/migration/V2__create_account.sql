-- 02 注册使用唯一用户名的账号：账号表 + 不区分大小写的用户名唯一约束。
-- 数据库层判重兜底：username_normalized 为生成列，恒等于 UPPER(username)，
-- 其上的唯一约束保证 Alice / alice 等大小写变体不能重复插入。
-- password_hash 只存 PBKDF2 哈希（含独立随机盐），不存明文密码。

CREATE TABLE account (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    username            VARCHAR(255) NOT NULL,
    username_normalized VARCHAR(255) GENERATED ALWAYS AS (UPPER(username)),
    password_hash       VARCHAR(255) NOT NULL,
    created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_account_username_normalized UNIQUE (username_normalized)
);
