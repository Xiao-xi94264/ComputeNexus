-- 01 公开查看算力租赁方案：建立平台、GPU 型号、方案与参考报价的最小表结构。
-- 表名与字段沿用词汇表（第三方平台 / GPU 型号 / 算力租赁方案 / 参考报价），唯一约束按规格第 3 节。
-- 结构按「可被后续报价登记与维护接口复用」设计：报价自带核验时间、到期时间与计费明细，
-- 供随后登记报价、配置有效期、CSV 导入等票直接写入；本票只读，不写入任何记录。
-- 计费明细的固定费用、计费用量、必收项允许为空：规格第 3 节要求未知项保持缺失，
-- 只有计费方式与计费单价是判断「这份报价能否展示价格」的最低要求，保持非空。
-- V1–V5 保持不变。

CREATE TABLE platform (
    id                   BIGINT        NOT NULL AUTO_INCREMENT,
    name                 VARCHAR(255)  NOT NULL,
    source_url           VARCHAR(1024) NOT NULL,
    quote_validity_hours INT           NOT NULL DEFAULT 24,
    PRIMARY KEY (id),
    CONSTRAINT uk_platform_source_url UNIQUE (source_url)
);

CREATE TABLE gpu_model (
    id         BIGINT        NOT NULL AUTO_INCREMENT,
    name       VARCHAR(255)  NOT NULL,
    parameters VARCHAR(2048) NOT NULL,
    source_url VARCHAR(1024) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_gpu_model_source_url UNIQUE (source_url)
);

CREATE TABLE offer (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    platform_id      BIGINT        NOT NULL,
    gpu_model_id     BIGINT        NOT NULL,
    gpu_count        INT           NOT NULL,
    configuration    VARCHAR(500)  NOT NULL,
    source_url       VARCHAR(1024) NOT NULL,
    rental_entry_url VARCHAR(1024) NULL,
    entry_status     VARCHAR(32)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_offer_platform_source_model_config
        UNIQUE (platform_id, source_url, gpu_model_id, gpu_count, configuration),
    CONSTRAINT fk_offer_platform FOREIGN KEY (platform_id) REFERENCES platform (id),
    CONSTRAINT fk_offer_gpu_model FOREIGN KEY (gpu_model_id) REFERENCES gpu_model (id)
);

CREATE TABLE reference_quote (
    id               BIGINT         NOT NULL AUTO_INCREMENT,
    offer_id         BIGINT         NOT NULL,
    source_url       VARCHAR(1024)  NOT NULL,
    currency         VARCHAR(8)     NOT NULL,
    billing_mode     VARCHAR(64)    NOT NULL,
    unit_price       DECIMAL(12, 2) NOT NULL,
    fixed_fee        DECIMAL(12, 2) NULL,
    billing_quantity DECIMAL(12, 4) NULL,
    mandatory_fee    DECIMAL(12, 2) NULL,
    verified_at      TIMESTAMP      NOT NULL,
    expires_at       TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_reference_quote_offer_verified_at UNIQUE (offer_id, verified_at),
    CONSTRAINT fk_reference_quote_offer FOREIGN KEY (offer_id) REFERENCES offer (id)
);
