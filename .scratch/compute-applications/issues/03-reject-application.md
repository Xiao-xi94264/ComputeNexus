# 03 拒绝待审批申请

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/02

## 目标

团队负责人结束一笔不予批准的申请并保留原因。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

拒绝动作、审批记录、状态流转、验收。

## 验收标准

- [x] 拒绝待审批申请后，查询显示已拒绝并保留原因。
- [x] 数据库查询显示已占用预算和预算流水保持原值，终态申请不能重新批准。

## Answer

实现提交：`edcf55c`（`compute-applications-03: 实现拒绝待审批申请并保存审批记录`）。
本票工作树基于上一组已集成并通过全量测试的 main `6147433`（Merge compute-applications-02，
迁移至 V14）。部署时由 Flyway 执行 `V15__create_approval_record.sql` 建审批记录表，无需手工步骤。

### 开工前与需求方确认的口径

1. 决策请求体：`action` 取 `APPROVE` / `RETURN` / `REJECT`，`reason` 必填（拒绝时缺失或空白
   422 INVALID_INPUT）。规格第 4 节入参只写「批准或退回或拒绝、原因」，字段名与取值属
   「自定，待复核」范围。
2. 本票未接线的动作（APPROVE、RETURN）返回 422 INVALID_INPUT「该动作暂未支持」，不触碰
   申请状态；7-4、7-5 在同一入口接线后改为真实处理。
3. 操作编号为 UUID 字符串（`VARCHAR(64)`，业务唯一约束）。基线无先例，规格复核清单把它
   归入「自定，待复核」。
4. 拒绝同样照记负责人自审标记（审批人等于申请人时为真），使审批历史完整反映「负责人
   处理了本人申请」。

### 新增接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/applications/{applicationId}/decisions` | 决策共用入口，本票接线拒绝分支。200 返回处理后的申请、本次审批记录与批准金额（拒绝时批准金额省略） |

详情 `GET /api/v1/applications/{applicationId}` 扩展 `approvalRecords` 字段：按记录时间与
编号升序展开审批记录（规格第 4 节详情口径）；尚无审批动作时为空列表。决策响应内嵌的
申请也带同一份本次审批记录，避免客户端从 `application.approvalRecords` 读到空列表。

### 校验链与共享构件（任一步失败整体不写入，状态与预算保持原值）

1. 未登录 `401 AUTH_REQUIRED`；动作缺失、未知或拒绝原因空白 `422 INVALID_INPUT`。
2. 复用 01 票门禁 `ApplicationApprovalAccessService.requireApprover`：申请不存在或超出
   查看范围 `404 APPLICATION_NOT_FOUND`，可见但非所属团队负责人 `403 FORBIDDEN`。
3. 共享状态校验 `requirePendingApproval`：只有待审批能被流转；对已拒绝、已取消、已结算
   等终态的任何审批动作（含重复拒绝、对已拒绝申请调用批准）返回 `409 INVALID_TRANSITION`
   （新增 `ErrorCode.APPLICATION_INVALID_TRANSITION`，沿用规格 decisions 错误码）。7-5
   批准接线后由同一校验保证「已拒绝终态不能批准」，本票已用 APPROVE 请求预验。
4. 状态流转用 `ComputeApplicationRepository.updateStatusIfCurrent` 的数据库谓词
   （`WHERE status = 'PENDING_APPROVAL'`）限定，读取与写入之间状态被并发改变时 0 行、
   抛 409 并整体回滚（含刚写入的审批记录），不产生半条记录。

### 数据

`V15__create_approval_record.sql` 建审批记录表 `approval_record`：算力申请、申请变更、
操作编号、操作、审批人、负责人自审、批准金额、原因、记录时间（规格第 3 节）；操作编号
业务唯一，批准金额只在批准动作有值（拒绝、退回、取消为空），申请变更关联列随 04 票建
申请变更表后补外键。表名与字段沿用词汇表原词——词汇表中审批记录、操作编号、申请变更、
操作、审批人等词条由主仓待提交的 GLOSSARY 批量补充覆盖（本分支不重复添加，避免集成
冲突；V15 注释命名与该变更对齐）。操作编号 UUID 为自定口径，随本票 Answer 留痕
（`docs/agents/domain.md` 的 ADR 建议以票面记录代替，与前票确认口径的处理方式一致）。

### 范围与已知边界

- 预算流水表在基线中尚不存在（V8 注释明确预算流水属后续票），「流水保持原值」验收以
  `team_budget.occupied_budget` 与 `project_budget.occupied_budget` 两级占用核对为准；
  流水表建立后可在集成时复验。
- 详情的「申请变更状态」字段随 04 票接线（票面与规格一致：申请变更分表留给 04 票）。
- 审查已确认保留两项：动作/原因 422 先于门禁 403/404（与 02 票提交入口「先入参校验后
  权限」的既有顺序一致）；`CANCEL` 枚举与申请变更空列为有注释的预留，注明于此。

### 验收证据

`ApplicationDecisionTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；申请由 02 票
真实提交入口准备为待审批）：

1. 拒绝主路径（`#teamOwnerRejectsPendingApplicationAndDetailShowsRejectedWithReason`）
   - 负责人 `POST /applications/{id}/decisions`（REJECT + 原因）→ 200：`status=REJECTED`，
     批准金额字段省略；审批记录含 `action=REJECT`、`approverAccountId=负责人`、原因、
     非空操作编号、`ownerSelfReview=false`。
   - 数据库：`compute_application.status='REJECTED'`、`approved_amount` 为空，`approval_record`
     1 行且各列与响应一致。
   - 拒绝前后 `team_budget.occupied_budget` 与 `project_budget.occupied_budget` 均保持 0
     （两级预算占用不变；流水表见「范围与已知边界」）。
   - 详情接口（负责人与申请人各读一次）→ 200，`status=REJECTED`，`approvalRecords` 1 条，
     原因、审批人、操作编号与决策响应一致。
2. 负责人自拒（`#teamOwnerSelfRejectOwnApplicationMarksSelfReview`）：负责人提交本人申请
   后拒绝 → 200，审批记录 `ownerSelfReview=true`。
3. 越权与非法输入（`#rejectionGuardsKeepApplicationAndApprovalRecordUnchanged`）
   - 未登录 401 `AUTH_REQUIRED`；申请人本人（可见非负责人）403 `FORBIDDEN`；
     其他团队负责人与无团队身份账号 404 `APPLICATION_NOT_FOUND`（与未知编号同响应）。
   - APPROVE、RETURN → 422 `INVALID_INPUT`（暂未支持）；未知动作、缺动作、拒绝原因缺失/
     空白、非法申请编号（按不可见 404）各自拒绝。
   - 以上全部失败后申请保持 `PENDING_APPROVAL`，`approval_record` 零写入，两级占用仍为 0。
4. 终态流转（`#repeatedRejectionOnTerminalStateIsRefused`）：首次拒绝 200 后，重复拒绝
   409 `INVALID_TRANSITION`；对已拒绝申请调用 APPROVE 同样 409（共享状态校验，7-5 用真实
   批准请求复验）；状态保持 `REJECTED`，审批记录仍 1 行（无重复追加），两级占用仍为 0。

## TDD 证据

1. 红灯：先写 4 条验收测试（拒绝主路径 + 自拒标记 + 越权/非法输入 + 终态流转）。
   运行失败：`BadSqlGrammar [DELETE FROM approval_record]`（审批记录表不存在，V15 未建），
   4 条全红——与 02 票「表不存在即红」的形态一致。
2. 绿灯：实现 V15 迁移、`ApplicationApprovalRecord`/`ApplicationDecisionAction` 领域、
   `ApplicationApprovalRecordRepository`、`updateStatusIfCurrent` 流转谓词、
   `ApplicationDecisionService`（决策入口 + 拒绝分支 + 共享状态校验）、POST 路由与详情
   `approvalRecords` 后，出现 3 处 500：决策响应装配审批记录视图时主键未回填
   （`record.setId` 缺失）→ 回填后 3 条转绿；剩 1 处为测试自身的夹具问题
   （H2 `queryForMap` 返回大写列名，JSON 键断言取空）→ 改为按列查询后 4 条全绿。
3. code-review 复测修复：
   - 决策响应内嵌申请改用 `ApplicationDetail.from(handled, null, List.of(record))`，
     `application.approvalRecords` 不再恒为空（Spec 轴发现）。
   - 内联查询服务中纯转发的 `toDetail`（Middle Man）；「算力申请不存在」文案抽为常量，
     与本类其他消息一致（Standards 轴）。
   - 词汇表词条不重复添加（主仓待提交变更已覆盖），ADR 建议以票面记录代替，均在
     「数据」与「范围与已知边界」注明。
   - 修复后复测：`ApplicationDecisionTest` 4 条全绿；`mvn clean verify` 全量
     **238 个测试，0 失败，0 错误，BUILD SUCCESS**。
