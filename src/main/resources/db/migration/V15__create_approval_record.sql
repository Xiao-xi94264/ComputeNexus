-- 03 拒绝待审批申请：建立审批记录表。
-- 表名与字段沿用词汇表（审批记录 / 算力申请 / 申请变更 / 操作编号 / 操作 / 审批人 /
-- 负责人自审 / 批准金额 / 原因 / 记录时间），唯一约束按规格第 3 节：编号唯一（主键）、
-- 操作编号分别唯一（业务唯一约束）。
--
-- 审批记录由批准、退回、拒绝、取消等审批动作共用一行一次写入，写入后不再更新：
--   * 操作 = 审批动作取值（APPROVE / RETURN / REJECT / CANCEL，规格第 2.1 节的流转动作）；
--   * 批准金额只在批准动作有值（拒绝、退回、取消不产生批准额度），允许为空；
--   * 负责人自审按词汇表口径标记审批人是否处理本人申请，拒绝等动作照记；
--   * 原因按规格 2.1「拒绝或退回……记录原因」保存，拒绝动作在服务层强制必填，
--     列级允许为空，为批准等其他动作的口径留实现余地；
--   * 申请变更关联列随 04「申请变更」票建表后补外键，本票不提前建。
-- 操作编号为本票自定口径（规格第 5 节「路径、状态码和错误码为自定，待复核」范围内
-- 经需求方确认）：每次审批动作生成一个 UUID 存入，全局唯一、可追溯。

CREATE TABLE approval_record (
    id                    BIGINT         NOT NULL AUTO_INCREMENT,
    application_id        BIGINT         NOT NULL,
    application_change_id BIGINT         NULL,
    operation_no          VARCHAR(64)    NOT NULL,
    action                VARCHAR(32)    NOT NULL,
    approver_account_id   BIGINT         NOT NULL,
    owner_self_review     BOOLEAN        NOT NULL,
    approved_amount       DECIMAL(12, 2) NULL,
    reason                VARCHAR(500)   NULL,
    recorded_at           TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_approval_record_operation UNIQUE (operation_no),
    CONSTRAINT fk_approval_record_application FOREIGN KEY (application_id)
        REFERENCES compute_application (id),
    CONSTRAINT fk_approval_record_approver FOREIGN KEY (approver_account_id)
        REFERENCES account (id)
);

-- 详情按申请编号展开审批记录，按记录时间与编号升序呈现操作历史。
CREATE INDEX idx_approval_record_application ON approval_record (application_id, recorded_at, id);
