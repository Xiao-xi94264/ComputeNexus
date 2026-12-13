# 08 确认未租借后取消并释放已批准额度

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/05

## 目标

负责人在核实未发生租借后取消获批申请。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

已批准申请取消、两级占用释放、验收。

## 验收标准

- [x] 确认未租借后，HTTP 返回已取消和释放额度，查询两级占用同步下降。
- [x] 已发生租借的申请取消时返回 RENTAL_ALREADY_OCCURRED，并且占用保持不变。

## Answer

实现提交：`f3e2265`（`compute-applications-08: 实现负责人确认未租借后取消已批准申请并释放两级预算`）。
分支 `compute-applications-08`，工作树 `D:\Code\ComputeNexus-wt\compute-applications-08`。

### 基线

`main`=`ad6ea11` 不含 7-7 的取消入口与 8-2 的费用登记，两者分别在
`compute-applications-07`=`9af1da2` 与 `expense-reporting-02`=`1c0a223`。经需求方确认，
从 `main` 开工作树后先以 `--no-ff` 合并这两个已 resolved 分支（`e75c5da`、`47e5c8f`），
再只实现本票。前置分支自带票面，未改动其实现。合并后基线全量测试通过（271 个）。

### 接口

沿用 7-7 的 `POST /api/v1/applications/{applicationId}/cancellation`，按状态分派：

| 请求字段 | 适用分支 | 口径 |
| --- | --- | --- |
| `reason` | 全部分支 | 必填，写入取消记录 |
| `confirmedNoRental` | 仅已批准 | 必须为 `true`；缺失或 `false` 返回 422 `INVALID_INPUT` |

成功统一返回 `200` + `ApplicationCancellationResponse`：`application`（含全部审批记录）、
`cancellationRecord`（`action=CANCEL`、办理人、原因、操作编号）与 `releasedAmount`。
未批准分支 `releasedAmount=0.00`；已批准分支等于该申请仍占用的批准金额。

### 状态与权限

| 当前状态 | 谁可办理 | 结果 |
| --- | --- | --- |
| 待审批、待修改 | 原申请人 | 200 已取消，释放 0.00，预算与流水不变（7-7 原样） |
| 已批准 | 所属团队负责人 | 确认未租借后 200 已取消，同额释放两级占用并写两条流水 |
| 已批准 | 原申请人或其他可见成员 | 409 `INVALID_TRANSITION`（沿用 7-7 对已批准不开放取消的结果） |
| 待费用确认、已结算 | 任意可见账号 | 409 `RENTAL_ALREADY_OCCURRED` |
| 已拒绝、已取消 | 任意可见账号 | 409 `INVALID_TRANSITION` |

不可见（不存在、非法编号、跨团队、成员关系失效）一律 404 `APPLICATION_NOT_FOUND`；
未登录 401 `AUTH_REQUIRED`。

### 已租借判定

以库内业务记录为硬证据，请求声明不能覆盖：

1. 该申请已有费用登记（8-2 的 `expense` 行）；
2. 或申请状态已过已批准（`PENDING_EXPENSE_CONFIRMATION`、`SETTLED`）。

任一成立即返回 409 `RENTAL_ALREADY_OCCURRED`，不改变状态、占用、流水与审批记录。
已批准且无上述记录时才校验 `confirmedNoRental=true`。状态谓词因并发费用登记而写入 0 行时，
二次判定费用登记或新状态，仍按已租借返回，而不是笼统的状态冲突。

### 事务与并发

`ApplicationCancellationService#cancel` 为单一事务。已批准分支先锁定团队预算行、再锁定项目
预算行，固定「团队先于项目」的加锁顺序；两项占用都不低于释放金额后才执行：

1. `UPDATE ... WHERE id = ? AND status = 'APPROVED'` 流转为已取消；
2. 团队、项目占用同额减少（SQL 带 `occupied_budget >= :amount` 谓词兜底）；
3. 写一条 `CANCEL` 审批记录；
4. 以同一操作编号写 `TEAM`、`PROJECT` 两条 `RELEASE` 流水。

任一步失败整体回滚，状态、两级占用、流水与审批记录保持原值；重复取消由状态谓词拦住，
不会重复释放。

### 口径与边界

- 释放金额取 `approvedAmount`（该申请仍未结算的全部占用）。本票不处理追加预算后的部分释放，
  当前占用与批准金额一致。
- 取消动作的负责人自审恒为 `false`：自审只适用于负责人以审批身份处理本人申请；负责人取消
  本人申请也记否（与 7-7 及词汇表「负责人自审」一致）。
- 新增错误码 `RENTAL_ALREADY_OCCURRED`（409），紧跟算力申请错误码分组。
- 7-7 的 `ApplicationCancellationTest` 仅更新「已批准留给 7-8」的过期注释，断言不变：
  原申请人对已批准申请仍为 409，且不释放。
- `GLOSSARY.md` 未改：主仓工作区已有一批 107 行未提交的词汇扩充（含「释放额度」），
  与 7-4/7-5/7-7 的处理一致，「确认未租借」建议随该批一并补入，避免与该表集成冲突。
- 成员关系失效后的随离队取消、申请变更的取消不在本票。

### 验收证据

`ApplicationApprovedCancellationTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；
申请由 02 票真实提交入口准备，批准走 05 票决策入口，已租借由 8-2 真实费用登记入口准备）：

1. 成功释放（`#ownerCancelsApprovedApplicationAndReleasesBothBudgets`）
   - 负责人 `POST /cancellation`（原因 + `confirmedNoRental=true`）→ 200：
     `application.status=CANCELLED`、`approvedAmount=1894.00`、`releasedAmount=1894.00`；
     取消记录 `action=CANCEL`、办理人为负责人、`ownerSelfReview=false`、操作编号非空。
   - 库内：状态 `CANCELLED`、批准金额保留 1894.00；两级 `occupied_budget` 均降为 0.00；
     `budget_transaction` 4 行 = 批准 2 条 `OCCUPY` + 取消 2 条 `RELEASE`；两条释放共用
     新操作编号，`budget_object` 分别为 `TEAM`/`PROJECT`，`amount_before=1894.00`、
     `amount_after=0.00`。
   - 预算查询：团队 `occupiedBudget=0.00`、`availableBudget=10000.00`；
     项目 `occupiedBudget=0.00`、`remainingLimit=5000.00`。
   - 详情：`CANCELLED`，`approvalRecords` 按序为 `APPROVE`、`CANCEL`，取消原因可回查。
2. 已租借拦截（`#rentalRecordedThroughExpenseSubmissionBlocksCancellationAndKeepsEverything`）
   - 先经 8-2 `POST /expense` 登记 1600.75 与一张凭证 → 申请 `PENDING_EXPENSE_CONFIRMATION`。
   - 再以 `confirmedNoRental=true` 取消 → 409 `RENTAL_ALREADY_OCCURRED`。
   - 状态、两级占用 1894.00、流水仍 2 条、审批记录仍 1 条、费用登记仍 1 条。
3. 已结算拦截（`#settledApplicationIsTreatedAsRentalOccurredWithoutRelease`）
   - 状态置 `SETTLED` 后取消 → 409 `RENTAL_ALREADY_OCCURRED`，占用与流水不变。
4. 重复取消（`#repeatedCancellationDoesNotReleaseTwice`）
   - 首次 200 后再次取消 → 409 `INVALID_TRANSITION`；释放流水仍 2 条、总流水仍 4 条、
     审批记录仍 2 条，两级占用保持 0.00。
5. 权限与确认（`#approvedCancellationRequiresOwnerAndConfirmationWithoutChangingAnything`）
   - 未登录 401；原申请人 409；同队其他成员、其他团队负责人、无团队身份 404；
     `confirmedNoRental` 缺失/`false`、原因缺失均 422。
   - 全部失败后仍 `APPROVED`，占用 1894.00，流水 2 条，审批记录 1 条，无释放流水。
6. 7-7 原有用例 `ApplicationCancellationTest` 5 条全部通过，未批准分支未回归。

## TDD 证据

1. 红灯：先写 `ApplicationApprovedCancellationTest` 的 4 条用例，在合并后的基线运行
   `mvn -o -Dtest=ApplicationApprovedCancellationTest test` →
   `Tests run: 4, Failures: 4, Errors: 0`。四条的失败形态一致：负责人取消已批准申请
   `expected: 200 but was: 403`，缺确认字段 `expected: 422 but was: 403`，已租借
   `expected: 409 but was: 403`——当前 7-7 入口先要求原申请人，负责人被 403 拦住，
   证明缺的是已批准分支而不是断言写错。
2. 绿灯：接线 `RENTAL_ALREADY_OCCURRED`、`confirmedNoRental`、
   `BudgetOccupationRepository` 的同额释放、已批准分支与二次并发判定后，
   同一命令 `Tests run: 4, Failures: 0`；补 1 条已结算用例后 5/5 通过。
3. code-review（Standards 与 Spec 两轴并行）：按 `AGENTS.md`、`docs/agents/domain.md`、
   `docs/agents/issue-tracker.md`、`GLOSSARY.md`、ADR 0016/0017/0020 与 smell 基线审查。
   采纳并修复：取消记录的 `ownerSelfReview` 改为恒否（原实现会为负责人取消本人申请置真）；
   释放 SQL 增加 `occupied_budget >= :amount` 谓词；状态谓词 0 行时二次判定并发费用登记；
   取消记录复用同一操作编号与时刻，去掉重复 UUID/时钟；`RENTAL_ALREADY_OCCURRED` 移回
   算力申请错误码分组；补齐 `@throws` 口径；更新 7-7 过期注释。
   保留并记录：已批准非负责人的 409 与规格第 4 节「无权限 403」的差异，是沿用 7-7 对
   已批准状态不开放取消的既有结果；锁定/释放结构与批准分支同形，未抽取共用组件以避免
   改动 7-5 已验收实现；`GLOSSARY.md` 留给已有词汇扩充批次。
4. 复测：修复后 `mvn clean verify` 全量 **276 个测试，0 失败，0 错误，BUILD SUCCESS**
   （基线 271 + 本票 5）。
