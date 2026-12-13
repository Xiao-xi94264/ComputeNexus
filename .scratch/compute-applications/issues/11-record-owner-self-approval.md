# 11 审批负责人本人申请并标记自审

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/05

## 目标

按相同预算规则办理负责人自己的算力申请，留存自审标记。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

负责人自审记录、审批权限分支、验收。

## 验收标准

- [x] 负责人对本人申请的成功审批，与其他审批执行相同额度检查。
- [x] 查询审批记录能看到申请人、审批人及负责人自审标记。

## Answer

验收提交：`b3dacd8`（`compute-applications-11: 补齐负责人自审验收测试`）。
工作树基于 `main`=`ad6ea11`（已集成 7-5 批准与两级预算占用）。本票**未改动主代码**：
7-5 的 `ApplicationDecisionService#newRecord` 已按「审批人等于申请人」写
`ownerSelfReview`，审批门禁与提交入口本就允许负责人办理本人申请，因此不新增自审入口，
只补 HTTP 级验收与票记录。无迁移、无部署步骤。

### 开工前核对的口径与依据

1. 提交权限：负责人身份来自 `team.owner_account_id`，`ApplicationSubmissionService` 对负责人
   放行（规格第 1 节「可发起本人申请并自审」）；自审场景不需要额外成员关系。
2. 审批权限：`ApplicationApprovalAccessService#requireApprover` 只判「申请可见 + 所属团队负责人」，
   未排除申请人本人，与 ADR 0003「沿用相同的预算检查和占用规则」一致。
3. 额度校验：自审与审批普通成员申请共用 `ApplicationDecisionService#approve`，先锁团队预算行
   校验可用预算，再锁项目预算行校验剩余额度；任一不足返回 `409 INSUFFICIENT_BUDGET`，
   批准金额取申请金额，两级同额占用并以同一操作编号写两条 `OCCUPY` 流水（ADR 0016–0017）。
4. 自审标记：`approval_record.owner_self_review` 落库，决策响应与详情接口经
   `ApplicationApprovalRecordView.ownerSelfReview` 输出；审批人不是申请人时为 `false`。
5. 报价校验：当前报价校验在提交入口（`ApplicationProposalAssembler#resolve`，过期返回
   `409 QUOTE_UPDATE_REQUIRED`），自审提交与普通成员提交共用同一入口。审批时的报价重核属
   7-6，7-6 尚未并入本基线，本票不提前实现；自审与普通审批走同一 `decide` 入口，7-6 落地后
   自动覆盖，无需为自审单开分支。

### 验收证据

`ApplicationOwnerSelfApprovalTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；
申请由真实提交入口准备，批准走真实决策入口）：

1. 本人提交并自审（`#ownerSubmitsAndApprovesOwnApplicationWithSelfReviewAndSameBudgetOccupation`）
   - 负责人本人 `POST /teams/{id}/applications` → 201：`applicantAccountId`/`handlerAccountId`
     均为负责人，`applicantUsername` 为负责人用户名，状态 `PENDING_APPROVAL`，快照绑定同一
     有效报价（`snapshot.offerId` 一致、核验时间非空）。
   - 同一账号 `POST /applications/{id}/decisions`（APPROVE）→ 200：`approvedAmount=1894.00`
     等于申请金额，`application.status=APPROVED`、`application.approvedAmount=1894.00`。
   - 审批记录：`action=APPROVE`、`approverAccountId=负责人`、`ownerSelfReview=true`、
     `approvedAmount=1894.00`、操作编号非空。
   - 数据库：`compute_application.applicant_account_id` 与 `approval_record.approver_account_id`
     均为负责人，`approval_record.owner_self_review=true`，审批记录 1 行。
   - 两级占用各记 1894.00 一次；`budget_transaction` 2 行、同一 `operation_no`，
     `budget_object` 分别为 `TEAM`/`PROJECT`，`change_type=OCCUPY`，`0.00 → 1894.00`。
   - 预算查询：团队 `occupiedBudget=1894.00`、`availableBudget=8106.00`；项目
     `occupiedBudget=1894.00`、`remainingLimit=3106.00`。
   - HTTP 回查 `GET /applications/{id}`：`applicantAccountId`/`applicantUsername` 为负责人，
     `approvalRecords[0].approverAccountId` 为负责人、`ownerSelfReview=true`、
     操作编号与决策响应一致。
2. 审批他人申请不标自审（`#ownerApprovingMemberApplicationIsNotMarkedSelfReview`）
   - 成员提交、负责人批准 → 200：`ownerSelfReview=false`（响应、详情、数据库一致），
     申请人仍为成员，两级占用同额各记一次。
3. 自审遇团队额度不足（`#selfApprovalIsBlockedByTeamBudgetShortfallWithoutOccupation`）
   - 团队 1000.00、项目 500.00，本人申请 1894.00 → 409 `INSUFFICIENT_BUDGET`，原因含「团队」。
   - 申请仍 `PENDING_APPROVAL`、批准金额为空、审批记录与流水 0 行、两级占用 0；团队可用仍
     1000.00、项目剩余仍 500.00，无额外占用。
   - 同一额度下普通成员的申请由同一负责人审批，返回同一错误码与同一原因文案，证明自审与
     普通审批共用同一校验点。
4. 自审遇项目额度不足（`#selfApprovalIsBlockedByProjectLimitShortfallWithoutOccupation`）
   - 团队 10000.00、项目 1000.00 → 409 `INSUFFICIENT_BUDGET`，原因含「项目」；状态、批准金额、
     审批记录、流水、两级占用全部未变；团队可用 10000.00、项目剩余 1000.00。
5. 提交沿用同一报价校验（`#ownerSubmissionUsesSameQuoteValidation`）
   - 负责人用过期报价提交 → 409 `QUOTE_UPDATE_REQUIRED`，未写入申请与快照。

### code-review 结论

- Standards（`AGENTS.md`、`docs/agents/domain.md`、`docs/agents/issue-tracker.md`、`GLOSSARY.md`
  与 smell 基线）：无硬违规。判断项处理：夹具与 05 票测试重复沿用各票独立夹具的既有做法；
  `8106.00`/`3106.00` 已补「10000−1894 / 5000−1894」推导注释；`ownerSelfReview=false` 前补
  `has("ownerSelfReview")` 断言，避免字段缺失时 `asBoolean()` 按 false 空过。
- Spec（算力申请规格 1/2.1/3/4、ADR 0003/0016/0017、05 票 Answer）：两条验收与用户补充要求
  均覆盖。按审查意见把「额度不足对照」补进同一测试：自审与成员申请在同一处、按同一原因被拦。
  审批时报价重核确认为 7-6 范围，本票不实现、不越票。
- 审查未改动主代码，仅加固测试断言与注释。

## TDD 证据

1. 基线先行：`mvn -B -Dtest=ApplicationApprovalTest test` → `Tests run: 6, Failures: 0, Errors: 0`，
   确认 05 的批准与两级占用在 `main` 上可用。
2. 新增 `ApplicationOwnerSelfApprovalTest` 首次运行即 **5 条全绿，无红灯**。如实记录：本票是
   验证型任务，7-5 已写入的行为本身满足验收，因此不存在「红→绿」过程，未为制造红灯而改动实现。
3. 变异校验（证明断言非空过）：临时把 `newRecord` 的 `setOwnerSelfReview` 固定为 `false`，
   `#ownerSubmitsAndApprovesOwnApplicationWithSelfReviewAndSameBudgetOccupation` 失败于
   「审批人等于申请人时应标记负责人自审」；随即还原，`git diff` 为空，5 条复绿。该改动未提交。
4. 专项：`mvn -B -Dtest=ApplicationOwnerSelfApprovalTest test` → `Tests run: 5, Failures: 0,
   Errors: 0`。
5. 全量复测：`mvn -B clean verify` → `Tests run: 264, Failures: 0, Errors: 0, Skipped: 0`，
   BUILD SUCCESS，进程退出码 0（基线 + 本票 5 条）。
