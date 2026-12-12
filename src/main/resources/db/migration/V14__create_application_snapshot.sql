-- 02 提交算力申请并保存方案和报价快照：建立方案和报价快照表。
-- 表名与字段沿用词汇表（方案和报价快照 / 算力申请 / 算力租赁方案 / 第三方平台 / GPU 型号 /
-- 卡数 / 配套配置 / 租用时长 / 计费明细 / 来源链接 / 核验时间 / 申请金额 / 修订序号），
-- 唯一约束按规格第 3 节：编号唯一（主键），同一算力申请与修订序号的组合唯一。
--
-- 快照按提交当时的值保存名称与文本（第三方平台、GPU 型号、配套配置、计费明细各列），
-- 不随后续方案配置与报价更新而变化，使提交依据可独立还原（ADR 0018）。
-- 来源链接取报价的核对来源：快照保存的核验时间与计费明细都属于这笔报价。
-- 计费明细拆成计费方式、计费单价、固定费用、计费用量、必收项各列，列宽与 V6 的
-- reference_quote 对齐；固定费用、计费用量、必收项允许为空，与报价登记的未知项口径一致。
-- 费用不全时保存已知费用与待确认项（规格 2.1：审批以申请金额和两项额度为准）；
-- 待确认项各词以逗号连接，估算完整时预计总费用列有值、已知费用与待确认项为空。
-- 修订序号从 1 开始：初次提交为 1，重提与方案变更随后续票递增；
-- 申请变更关联列同样随 04 票加列，本票不提前建。
-- 集成时 V13 用于采集记录，申请快照使用 V14。

CREATE TABLE application_snapshot (
    id                    BIGINT         NOT NULL AUTO_INCREMENT,
    application_id        BIGINT         NOT NULL,
    offer_id              BIGINT         NOT NULL,
    platform_name         VARCHAR(255)   NOT NULL,
    gpu_model_name        VARCHAR(255)   NOT NULL,
    gpu_count             INT            NOT NULL,
    configuration         VARCHAR(500)   NOT NULL,
    rental_duration_hours DECIMAL(10, 2) NOT NULL,
    currency              VARCHAR(8)     NOT NULL,
    billing_mode          VARCHAR(64)    NOT NULL,
    unit_price            DECIMAL(12, 2) NOT NULL,
    fixed_fee             DECIMAL(12, 2) NULL,
    billing_quantity      DECIMAL(12, 4) NULL,
    mandatory_fee         DECIMAL(12, 2) NULL,
    source_url            VARCHAR(1024)  NOT NULL,
    verified_at           TIMESTAMP      NOT NULL,
    requested_amount      DECIMAL(12, 2) NOT NULL,
    revision              INT            NOT NULL,
    estimated_total_cost  DECIMAL(12, 2) NULL,
    known_cost            DECIMAL(12, 2) NULL,
    pending_items         VARCHAR(500)   NULL,
    recorded_at           TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    -- 同一算力申请内修订序号递增且唯一：重提与方案变更各留一版（规格第 3 节组合唯一）。
    CONSTRAINT uk_application_snapshot_application_revision UNIQUE (application_id, revision),
    CONSTRAINT fk_application_snapshot_application FOREIGN KEY (application_id)
        REFERENCES compute_application (id),
    CONSTRAINT fk_application_snapshot_offer FOREIGN KEY (offer_id) REFERENCES offer (id)
);

-- 申请详情按申请编号取适用快照（现行修订序号最大的一版）。
CREATE INDEX idx_application_snapshot_application ON application_snapshot (application_id, revision DESC);
