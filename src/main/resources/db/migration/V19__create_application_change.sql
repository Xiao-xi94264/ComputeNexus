-- 10 批准超额部分的追加预算：建立申请变更表。
-- 表名与字段沿用词汇表（申请变更 / 算力申请 / 变动类型 / 方案和报价快照 / 追加金额 /
-- 原因 / 状态 / 记录时间），唯一约束按规格第 3 节：编号唯一（主键）、
-- 同一算力申请至多有一项待审批的申请变更。
--
-- 变动类型取规格第 2.2 节的两类用途：SUPPLEMENTAL_BUDGET（追加预算审批）、
-- OFFER_CHANGE（方案变更，留给 7-9）。本票只写入 SUPPLEMENTAL_BUDGET，
-- 追加金额是该次申请的差额，快照关联列对追加类型为空，方案变更由 7-9 填入。
-- 状态取词汇表：PENDING_APPROVAL 待审批、APPROVED 已批准、REJECTED 已拒绝、CANCELLED 已取消。
--
-- 「至多一项待审批变更」由 pending_application_id 保证：待审批时写入所属申请编号，
-- 离开待审批时在同一语句里置空，该列上的唯一约束于是把并发提交的第二项挡在库层
-- （H2 的唯一约束允许多行为 NULL，已结束的历史变更不互相冲突）。CHECK 约束保证该列与
-- 状态始终一致，避免只改状态而漏释放待审批名额。
--
-- 审批记录、预算流水与申请变更的关联沿用既有表：approval_record 的
-- application_change_id 列在 V15 已建（当时留空），本票起始写入该列，不外键到本表
-- 之外的既有结构；两级流水沿用 V16 的 budget_transaction，追加占用与首次批准同形，
-- 只是金额为差额、操作编号另取一个。

CREATE TABLE application_change (
    id                     BIGINT         NOT NULL AUTO_INCREMENT,
    application_id         BIGINT         NOT NULL,
    change_type            VARCHAR(32)    NOT NULL,
    snapshot_id            BIGINT         NULL,
    supplemental_amount    DECIMAL(12, 2) NULL,
    reason                 VARCHAR(500)   NOT NULL,
    status                 VARCHAR(32)    NOT NULL,
    pending_application_id BIGINT         NULL,
    recorded_at            TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_application_change_pending UNIQUE (pending_application_id),
    CONSTRAINT ck_application_change_pending CHECK (
        (status = 'PENDING_APPROVAL' AND pending_application_id = application_id)
        OR (status <> 'PENDING_APPROVAL' AND pending_application_id IS NULL)),
    CONSTRAINT fk_application_change_application FOREIGN KEY (application_id)
        REFERENCES compute_application (id),
    CONSTRAINT fk_application_change_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES application_snapshot (id)
);

-- 详情与审批回查按申请展开变更，按记录时间与编号升序呈现提交历史。
CREATE INDEX idx_application_change_application ON application_change (application_id, recorded_at, id);
