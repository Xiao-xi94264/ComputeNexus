-- 基础迁移：建立算枢后端的最小表结构骨架。
-- 本迁移仅用于验证迁移入口与数据库连接，不承载任何业务逻辑。

-- 项目表（骨架占位，字段以词汇表为准，后续票再扩展）
CREATE TABLE project (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(255) NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
