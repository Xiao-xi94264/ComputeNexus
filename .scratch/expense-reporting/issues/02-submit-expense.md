# 02 登记一笔实际费用并保留申请占用

Type: task
Status: resolved
Blocked by: foundation/06, expense-reporting/01, compute-applications/05

## 目标

在已批准申请下接收费用明细和凭证，一份登记关联一笔申请。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

费用登记、费用明细、凭证关联及申请状态、验收。

## 验收标准

- [x] 提交多项费用和凭证后，返回一份费用登记、合计金额与待费用确认状态。
- [x] 再次提交第二份登记返回 EXPENSE_EXISTS，查询团队和项目占用仍为批准后的金额。

## Answer

实现提交 `8fb1687`，基线 `ad6ea11`（main）。依赖 `ed3391f`（expense-reporting/01）、`7e181e9`（compute-applications/05）、`6193871`（foundation/06）均已是基线祖先，迁移基线止于 V16，本票新增 V17。

### 入口与返回

`POST /api/v1/applications/{applicationId}/expense`，成功 `201` + `Result<ExpenseDetail>`。返回的 `ExpenseDetail` 与 01 票的 `GET /applications/{id}/expense` 同源（`ExpenseQueryService.detailOf`），含登记汇总、明细列表 `items`（按编号升序）、凭证明细列表 `evidences`（按编号升序）。币种取申请对应币种，登记不接受客户端传入币种。

### 登记人

依据 ADR 0004 与申请规格的归属口径，登记人限定为两类：

1. 申请人本人，且当前仍是 `ACTIVE` 团队成员；
2. 已**接手**该申请的负责人，即 `handler_account_id` 为本账号且本账号是团队负责人。

可见但非登记人（如未接手该申请的负责人）返回 `403 FORBIDDEN`；不可见（跨团队、未知或非法申请编号）一律 `404`，不泄露申请存在性。

### 金额与输入校验

- 明细至少一项；名称 trim 后非空、长度 ≤ 128。
- 单笔金额必须大于 0（与预算金额规则 `BudgetAmountRules` 的「非负」刻意分开，新增 `ExpenseAmountRules`），最多两位小数，且能落入 `DECIMAL(12,2)` 列宽。
- 明细合计即实际费用，同样走 `ExpenseAmountRules.requireRepresentable`，超列宽按 `INVALID_AMOUNT` 拒绝。
- 凭证链接 trim 后非空、≤ 1024；同请求内重复链接直接 `400 INVALID_INPUT`，不静默去重（去重会掩盖前端重复提交的缺陷）。

### 状态与重复登记

先判重复（`EXPENSE_EXISTS`），再判状态（`APPROVED` 才允许登记），最后才解析明细与凭证——重复登记是最具体的失败原因，优先返回。状态流转用 `updateStatusIfCurrent(applicationId, APPROVED, PENDING_EXPENSE_CONFIRMATION)` 的条件更新；条件更新影响 0 行时再判一次 `existsByApplicationId`，把并发窗口内的第二次提交仍收敛到 `EXPENSE_EXISTS`，而不是 `INVALID_TRANSITION`。

数据库层兜底：`expense` 上已有 `application_id` 唯一约束，插入捕获 `DuplicateKeyException` 同样映射为 `EXPENSE_EXISTS`。

### 数据与事务

单事务内完成：状态迁移 → 插入 `expense` → 插入 `expense_item` × n → 插入 `expense_evidence` × n。任一步失败全部回滚，不存在半条记录。复用 V12 的 `expense` 与 `expense_evidence`，本票只新增 `expense_item`（V17：`id / expense_id / name / amount DECIMAL(12,2)`，外键指向 `expense`，`(expense_id, id)` 索引）。

### 不越界

本票不写预算流水、不改两级占用、不改已确认支出。费用确认、退回、更正、追加审批与结算分别留给 03/04/05/07 票；登记后申请停留在 `PENDING_EXPENSE_CONFIRMATION`，占用仍为批准时的金额。

### 错误码

| 场景 | HTTP | code |
| --- | --- | --- |
| 金额 ≤ 0 / 超过两位小数 / 超列宽 / 非数字 | 422 | `INVALID_AMOUNT` |
| 无明细分项、名称或链接为空白、超长、重复链接、请求体不可解析 | 400 | `INVALID_INPUT` |
| 已有费用登记 | 409 | `EXPENSE_EXISTS` |
| 申请不处于已批准状态 | 409 | `INVALID_TRANSITION` |
| 可见但不是登记人 | 403 | `FORBIDDEN` |
| 未登录 / 申请不可见 | 401 / 404 | `UNAUTHORIZED` / `APPLICATION_NOT_FOUND` |

### 验收证据

`ExpenseSubmissionTest` 走真实 HTTP：真实登录、真实提交入口建申请、真实决策入口批准，再提交费用登记。

- `approvedApplicationRecordsItemsEvidenceAndKeepsOccupation`：三项明细合计 `1600.75`、两张凭证，`201`；回查明细与凭证顺序一致；DB 中 `SUM(expense_item.amount)` 等于 `expense.actual_amount`；申请转 `PENDING_EXPENSE_CONFIRMATION`；团队与项目占用仍为 `1894.00`，`confirmed_expense` 仍为 0；`budget_transaction` 仍是批准后的 2 行且逐字段等于登记前快照。
- `secondSubmissionReturnsExpenseExistsAndKeepsSingleRecord`：第二次提交 `409 EXPENSE_EXISTS`，`expense` 只有一行；绕过服务层直写同一申请仍被唯一约束拒绝（`DataAccessException`）。
- `onlyApprovedApplicationAcceptsExpense`：待审批、已拒绝的申请登记均 `409 INVALID_TRANSITION`。
- `invalidExpenseInputIsRejectedWithoutPartialWrite`：`0.00 / -1.00 / 10.005 / null / abc` → 422；无明细、缺名称、空白名称、空白链接、重复链接 → 400；每例之后 `expense / expense_item / expense_evidence` 均无新增行，申请状态未变。
- `expenseSubmissionReusesApplicationScopeAndAuthGuard`：未登录 401、跨团队 404、未知编号 404、非法编号 404、未接手申请的负责人 403、未知编号 404。
- `teamOwnerCannotRegisterForAnActiveMembersApplication`：在册成员本人的申请，负责人代办被拒 403。
- `ownerRegistersAfterTakingOverDepartedMembersApplication`：成员关系转 `LEFT`、`handler_account_id` 改为负责人后，原申请人 404，负责人 `201` 且 `registrar` 为负责人。

## TDD 证据

1. 红灯：先写 `ExpenseSubmissionTest`（6 个用例）并跑 `mvn clean verify`，`Tests run: 6, Errors: 6`，全部 `Table "EXPENSE_ITEM" not found`——V17 与实现类均不存在，符合预期。
2. 转绿：补 V17 迁移、实体、仓储、解析器与 `ExpenseSubmissionService`，本票用例 6/6 通过。
3. code-review 双轴（Standards + Spec）修正后复测，并按 Spec 轴缺口补第 7 个用例 `ownerRegistersAfterTakingOverDepartedMembersApplication`：
   - 登记人范围从「负责人即可代办」收紧为「申请人本人或已接手申请的负责人」，非登记人 403；
   - 条件更新影响 0 行时二次判定，避免并发下把 `EXPENSE_EXISTS` 误报为 `INVALID_TRANSITION`；
   - 校验顺序改为状态先于金额解析；
   - 同请求重复凭证链接由静默去重改为 400；
   - 三份 `GeneratedKeyHolder` 样板收敛为 `insertReturningId`，入参校验外移到 `ExpenseRequestParser`，半成品实体改为 `ExpenseItemInput`。
4. 最终 `mvn clean verify`：`Tests run: 266, Failures: 0, Errors: 0`，`BUILD SUCCESS`（基线 259 + 本票 7）。
