-- 11 建立自动采集接口并登记成功结果：建立采集记录表，承接 GET /admin/collection-runs 的真实读取。
-- 表名与字段沿用词汇表（采集记录）：编号、第三方平台、记录时间、状态、原因、算力租赁方案。
-- 编号唯一由主键保证；记录时间、状态与原因对应规格第 3 节字段，成功采集不写原因（12 票写失败原因）。
-- 算力租赁方案允许为空：成功采集指向本次登记报价所属的方案；平台级记录（12 票的采集失败
-- 可能不落到单个方案）保留可空。
-- V1–V12 保持不变。

CREATE TABLE collection_run (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    platform_id BIGINT        NOT NULL,
    recorded_at TIMESTAMP     NOT NULL,
    status      VARCHAR(32)   NOT NULL,
    reason      VARCHAR(500)  NULL,
    offer_id    BIGINT        NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_collection_run_platform FOREIGN KEY (platform_id) REFERENCES platform (id),
    CONSTRAINT fk_collection_run_offer FOREIGN KEY (offer_id) REFERENCES offer (id)
);
