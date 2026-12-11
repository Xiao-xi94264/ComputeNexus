-- 06 基础种子数据：为 project 补充团队归属外键。
-- V1 的 project 只有名称；本迁移让项目可以归属团队，并保持兼容：
-- team_id 允许为空，V1 已写入的历史项目与只写项目名称的既有测试都不受影响。
-- 种子项目的归属由 06 票的种子入口写入；V1–V4 保持不变。

ALTER TABLE project ADD COLUMN team_id BIGINT NULL;

ALTER TABLE project ADD CONSTRAINT fk_project_team FOREIGN KEY (team_id) REFERENCES team (id);
