-- 01 校验申请本人和所属团队的范围：建立算力申请的最小表结构。
-- 表名与字段沿用词汇表（算力申请 / 团队 / 项目 / 申请人 / 经办人 / 算力租赁方案 /
-- 申请金额 / 批准金额 / 币种 / 租用时长 / 状态 / 记录时间），唯一约束按规格第 3 节只有编号唯一（主键）。
-- 本票只读取：提交、快照、审批与取消接口留给 02 及之后的票，因此：
--   * 方案和报价快照、申请变更与审批记录分表留给 02、04 票，本票不建；
--   * 批准金额在待审批时为空，批准后才有值，因此允许为空；
--   * 状态与记录时间不设默认值，漏写直接失败，避免出现无法判定范围与顺序的半条记录。
-- 经办人初始等于申请人，成员离队后由负责人接手时改写，因此与申请人分成两列。
-- V1–V8 保持不变：V8 由团队预算票占用，本表在团队预算之后建立。

CREATE TABLE compute_application (
    id                    BIGINT         NOT NULL AUTO_INCREMENT,
    team_id               BIGINT         NOT NULL,
    project_id            BIGINT         NOT NULL,
    applicant_account_id  BIGINT         NOT NULL,
    handler_account_id    BIGINT         NOT NULL,
    offer_id              BIGINT         NOT NULL,
    requested_amount      DECIMAL(12, 2) NOT NULL,
    approved_amount       DECIMAL(12, 2) NULL,
    currency              VARCHAR(8)     NOT NULL,
    rental_duration_hours DECIMAL(10, 2) NOT NULL,
    status                VARCHAR(32)    NOT NULL,
    recorded_at           TIMESTAMP      NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_compute_application_team FOREIGN KEY (team_id) REFERENCES team (id),
    CONSTRAINT fk_compute_application_project FOREIGN KEY (project_id) REFERENCES project (id),
    CONSTRAINT fk_compute_application_applicant FOREIGN KEY (applicant_account_id) REFERENCES account (id),
    CONSTRAINT fk_compute_application_handler FOREIGN KEY (handler_account_id) REFERENCES account (id),
    CONSTRAINT fk_compute_application_offer FOREIGN KEY (offer_id) REFERENCES offer (id)
);

-- 团队申请列表按团队、记录时间倒序翻页，另一条按申请人本人限定范围。
CREATE INDEX idx_compute_application_team_recorded ON compute_application (team_id, recorded_at DESC, id DESC);
CREATE INDEX idx_compute_application_applicant ON compute_application (applicant_account_id);
