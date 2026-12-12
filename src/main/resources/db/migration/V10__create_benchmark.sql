-- 05 维护专业评测：为可追溯来源的评测结果建立独立表。
-- 表名与字段沿用词汇表（专业评测 / GPU 型号 / 来源链接 / 测试任务 / 测试条件 / 评测结果）。
-- 评测结果与 GPU 参数不是同一类数据：专业评测保留测试任务与测试条件，因此单独成表并以外键
-- 关联已有 GPU 型号（ADR 0009），不并入 gpu_model。
-- 唯一约束按规格第 3 节：来源链接、GPU 型号、测试任务与测试条件的组合唯一；
-- 编号仍由主键唯一保证。重复组合由数据库判重，服务层把唯一冲突转成 DUPLICATE_RECORD，
-- 因此不在应用内先查后写（并发下先查后写仍会漏判）。
-- 评测结果按文本保存原始指标记录，不在本表内拆分为指标行：规格未要求分项结构化。
-- V1–V7 保持不变。

CREATE TABLE benchmark (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    gpu_model_id   BIGINT        NOT NULL,
    source_url     VARCHAR(1024) NOT NULL,
    test_task      VARCHAR(255)  NOT NULL,
    test_condition VARCHAR(1024) NOT NULL,
    test_result    VARCHAR(2048) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_benchmark_source_model_task_condition
        UNIQUE (source_url, gpu_model_id, test_task, test_condition),
    CONSTRAINT fk_benchmark_gpu_model FOREIGN KEY (gpu_model_id) REFERENCES gpu_model (id)
);
