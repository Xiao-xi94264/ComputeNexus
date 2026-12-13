# 04 确认费用并同步结算预算

Type: task
Status: resolved
Blocked by: foundation/06, expense-reporting/02

## 目标

负责人确认合法费用时，在同一事务中结算团队及项目预算。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

费用确认、两级预算结算事务、验收。

## 验收标准

- [x] 评审费用凭证有效且费用不超过批准额度时，确认后申请进入已结算，返回确认金额及释放差额。
- [x] 查询同一操作编号的流水，可核对原占用减少、已确认支出增加和差额释放，团队与项目同步。
- [x] 缺有效凭证或费用未经额度校验时，确认请求失败且两个预算对象没有变化。

## Answer

实现提交 `c0365e0`，基线 `74fb338`（main）。依赖 expense-reporting/02（`8fb1687`）、foundation/06、team-budget 各票均已是基线祖先；迁移基线止于 V18，本票按排期使用预留的 V20（不占用 V19）。

### 入口与返回

`POST /api/v1/expenses/{expenseId}/confirmation`，请求体 `{"operationNumber": "..."}`，成功 `200` + `Result<ExpenseConfirmationResponse>`：`confirmedAmount`（确认金额 = 登记实际费用）、`releasedAmount`（释放差额 = 批准额度 − 确认金额）、`operationNumber`、`budgetTransactions`（同一操作编号的团队与项目两条流水）。权限复用 02 票的 `ExpenseAccessGuard.requireOwner`：仅所属团队负责人（含已接手申请的负责人）可确认；未登录 401、跨团队/不存在 404、同队普通成员可见但非负责人 403 `FORBIDDEN`。

### 校验顺序（规格第 4、5 节）

已结算登记 → 登记与申请均为 `PENDING_EXPENSE_CONFIRMATION`（否则 409 `INVALID_TRANSITION`）→ 明细合计等于登记实际费用（不一致按数据异常返回 409 `INVALID_TRANSITION`，见口径决定）→ 至少一份有效凭证（链接去空白后非空，缺失返回 422 `INVALID_EVIDENCE`）→ 实际费用超批准额度返回 409 `SUPPLEMENT_REQUIRED`。校验全部通过才进入结算事务，此前任何失败不改变登记、申请、两级占用与流水。

### 结算事务（规格第 5 节）

单事务内按固定顺序完成：

1. 沿用批准/取消的加锁顺序：`SELECT ... FOR UPDATE` 先锁团队预算行、再锁项目预算行；占用不足批准额度按内部不一致拒绝（正常入口不会发生，防御性校验）。
2. 状态用条件更新收敛并发：`settleIfPendingConfirmation` 把登记置为 `SETTLED` 并落确认人、操作编号、确认时间与释放差额；`updateStatusIfCurrent` 把申请置为 `SETTLED`。任一条件更新影响 0 行时回放或按 `INVALID_TRANSITION` 拒绝，整个事务不写预算。
3. 占用按批准额度整笔撤销（`occupied_budget >= amount` 谓词兜底）、已确认支出按确认金额增加，团队与项目同步；两者之差即释放差额 25.00（批准 100.00、确认 75.00）。
4. 以同一操作编号写两条 `SETTLE` 流水（`BudgetObject.TEAM/PROJECT`），变动前/变动后记该预算对象的占用（100.00→0.00），并关联 `expense_id`；已确认支出的增加经预算查询核对。

### 操作编号与重复结算

- `expense.operation_no` 唯一约束防止同一操作重复入账；结算时固化 `released_amount`，重放返回结算时的原值而非按当前额度重算（追加预算审批可能已改变批准额度）。
- 同一操作编号重放：登记已结算且编号一致 → 返回原确认金额、释放差额与原两条流水，不重新写入；换编号确认已结算登记 → 409 `INVALID_TRANSITION`。操作编号与在途结算冲突同样 409。同一请求重放的完整专项验收留给 06 票。

### 迁移 V20

`expense` 追加 `confirmed_by_account_id`、`operation_no`（唯一）、`confirmed_at`、`released_amount`；`budget_transaction` 追加 `expense_id`（外键 + 索引），补上 V16 注明由费用登记规格追加的关联列。

### 不越界

追加预算审批、费用更正、退回重提不在本票；重复确认（同编号重放返回原结果）的专项验收在 06 票。

## TDD 证据

1. 红灯：先写 `ExpenseConfirmationTest` 并跑 `mvn test -Dtest=ExpenseConfirmationTest`，端点、V20 迁移与结算服务均不存在，用例全部失败，符合预期。
2. 转绿：补 V20 迁移、请求/响应 DTO、`ExpenseSettlementService` 与控制器端点，本票用例全部通过。
3. code-review 双轴（Standards + Spec）修正：流水口径定为一行记该预算对象的占用前后（100.00→0.00），释放差额由 `released_amount` 固化；`budget_transaction` 增加 `expense_id` 关联列；并发收敛全部改为条件更新，0 行时回放或拒绝；测试 `@AfterEach` 清理顺序对齐流水外键；补充操作编号冲突用例 `operationNumberUsedByAnotherSettlementIsRejected`。
4. 最终 `mvn clean verify`：`Tests run: 315, Failures: 0, Errors: 0`，`BUILD SUCCESS`（基线 306 + 本票 9）。
