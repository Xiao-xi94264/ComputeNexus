# 03 退回费用并用原登记编号重提

Type: task
Status: resolved
Blocked by: foundation/06, expense-reporting/02

## 目标

负责人对凭证或金额有误的登记退回，允许原登记人修正重提。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

费用退回、原因和重提、验收。

## 验收标准

- [x] 负责人退回时，登记变为待修改并记录原因，算力申请仍待费用确认。
- [x] 重提后回到待费用确认且登记编号不变，查询两级预算占用保持原值。

## Answer

实现提交 `2e7b9b6`（`expense-reporting-03: 实现负责人退回费用并用原登记编号重提`），
基线 `53f2d95`（main）。依赖 expense-reporting/02（`8fb1687`）、foundation/06（`6193871`）
均已是基线祖先（`merge-base --is-ancestor` 为真）；迁移基线止于 V20，本票新增 V21。
部署步骤：Flyway 启动时自动应用 V21，无手工步骤。

### 入口与返回

`POST /api/v1/expenses/{expenseId}/return`，请求体 `{"reason": "..."}`，成功 `200` +
`Result<ExpenseDetail>`（`status=PENDING_REVISION`、`returnReason`、原明细与凭证）。
`PUT /api/v1/expenses/{expenseId}/resubmission`，请求体沿用 02 票提交结构（`items` + `evidences`），
成功 `200` + `Result<ExpenseDetail>`（原登记编号、`PENDING_EXPENSE_CONFIRMATION`、保留的
`returnReason`、替换后的明细与凭证）。两个入口响应均与 `GET /applications/{id}/expense`
同源（`ExpenseQueryService.detailOf`），不出现两处各拼一份字段的机会。

### 门禁与重提人

退回复用 `ExpenseAccessGuard.requireOwner`：不存在与不可见同为 404 `EXPENSE_NOT_FOUND`，
可见但非所属团队负责人 403 `FORBIDDEN`。重提新增 `ExpenseAccessGuard.requireVisible`
（只判可见性），再由抽出的 `ExpenseRegistrarGuard.isRegistrar` 校验登记人，与 02 票提交
同一口径：申请人本人（成员关系仍 `ACTIVE`）或接手该申请的负责人（`handler_account_id`
为本账号且本账号是负责人）。可见但非登记人 403；重提成功时登记人改写为重提人——
词汇表「登记人」定义为「提交或重提费用登记的申请人或接手的团队负责人」，原申请人
保留在算力申请表，不受影响。

### 状态与事务

- 退回：只有待费用确认可退回。条件更新 `returnIfPendingConfirmation` 一次写入
  待修改状态与原因，影响 0 行按 409 `INVALID_TRANSITION` 拒绝（并发确认/退回兜底）。
  算力申请不动（仍待费用确认），两级占用、已确认支出与流水不动，明细与凭证不动。
- 重提：只有待修改可重提，并防御性校验算力申请仍待费用确认。沿用 02 票「状态先于
  金额解析」的顺序，明细与凭证经同一 `ExpenseRequestParser` 与 `ExpenseAmountRules`；
  条件更新 `resubmitIfPendingRevision` 写回待费用确认、登记人与实际费用，明细与凭证
  整体删除重写。登记编号与退回原因不在更新列内：重提保留退回记录。
- 两个入口均单事务：任一步失败全部回滚，不存在半条记录。

### 迁移 V21

`expense` 追加 `return_reason VARCHAR(512) NULL`（规格第 3 节费用登记关键字段「原因」）。
规格第 3 节只列出费用登记、费用明细、费用凭证与费用更正记录四张表，无退回历史表，
「保留退回记录」因此落为本列：重提不清除，再次退回以最新原因覆盖。

### 口径决定（自定项）

- 退回原因缺失、空白或超长按 422 `INVALID_INPUT`（规格第 4 节对退回接口声明 422），
  新增 `ErrorCode.EXPENSE_INVALID_INPUT`（wire code 仍为 `INVALID_INPUT`，状态码 422）；
  请求体缺失或不可解析沿用控制器级 400（与 02/04 一致）。
- 退回原因上限 512 与列宽一致，规格未规定，为自定。
- `GET /applications/{id}/expense` 的 `ExpenseDetail` 增加 `returnReason`（未退回过时省略）：
  票面验收要求原因回查，重提后仍可回查即「保留退回记录」的可观察面。
- 重提凭证据解析器口径可为零张：确认时才要求至少一份有效凭证（04 票校验）。

### code-review 双轴结论

Standards 轴：`parseExpenseId` 与 NOT_FOUND 帮助方法的第三份副本沿用 01 票已记录的
「各服务自持编号解析」既有约定，未采纳抽取；提交与重提的明细写入循环语境不同
（新建 vs 整体替换），不强行共用；GLOSSARY 经核对已有「待修改」「原因」「登记人」
条目覆盖本票用词，未新增词条。Spec 轴：无缺失项；`returnReason` 出现在 GET 响应、
重提改写登记人两项均以票面验收与词汇表「登记人」定义为据。

### 验收证据

`ExpenseReturnAndResubmissionTest` 走真实 HTTP：真实登录、真实提交入口建申请、
真实决策入口批准 100.00、真实登记入口提交合计 75.00 的费用与凭证。

- `ownerReturnsPendingExpenseAndKeepsApplicationPendingConfirmation`：退回 `200`、
  `PENDING_REVISION`、原因落库并经读取入口回查；申请仍 `PENDING_EXPENSE_CONFIRMATION`，
  两级占用仍 `100.00`、`confirmed_expense` 仍 0、流水仍 2 条 OCCUPY；明细与凭证不动。
- `applicantResubmitsWithOriginalNumberAndReturnsToPendingConfirmation`：原编号 `200`、
  回到待费用确认，明细与凭证整体替换（旧 2 明细 + 2 凭证 → 新 2 明细 + 1 凭证）、
  实际费用 `70.00`、原因保留可回查；占用、支出与流水均为原值。
- `handlerOwnerResubmitsDepartedMembersReturnedExpense`：离队接手边界（沿用 02 票与
  8-8 票的验收边界）：原申请人离队后 404，接手负责人以原编号重提 `200` 且登记人
  改写为负责人，原因仍保留。
- `returnRequiresTeamOwnerAndVisibleExpense`：未登录 401、跨团队负责人/无团队身份/
  同队非申请人成员 404、申请人本人 403、未知与非法编号 404；全部失败后登记与申请
  状态、两级预算与流水无变化。
- `invalidReturnReasonIsRejectedWithoutPartialWrite`：缺失、空白、513 字均
  `422 INVALID_INPUT`，`return_reason` 保持 NULL、登记仍待费用确认；合法原因即可退回。
- `returnAndResubmissionRejectInvalidStates`：未退回不能重提 409；重复退回 409；
  待修改不能确认（04 票结算入口保留）409 且 `operation_no` 为空；重提并结算后，
  再次重提与再次退回均 409，两级预算为已结算原值。
- `invalidResubmissionIsRejectedWithoutPartialWrite`：`0.00 / -1.00 / 10.005 / abc`
  → 422 `INVALID_AMOUNT`；无明细、空白名称、空白链接、重复链接 → 400 `INVALID_INPUT`；
  未知与非法编号 404。每例之后登记仍待修改，原明细与凭证未被替换，实际费用与原因
  保持原值，两级占用与流水不变；合法重提即成功。

## TDD 证据

1. 红灯：先写 `ExpenseReturnAndResubmissionTest`（7 个用例，纯 JSON 断言，不依赖未实现
   类型）并跑 `mvn -B test -Dtest=ExpenseReturnAndResubmissionTest`，
   `Tests run: 7, Failures: 7`——两个端点不存在，全部 404，符合预期。
2. 转绿：补 V21 迁移、`Expense.returnReason`、仓储条件更新与替换方法、
   `ExpenseRegistrarGuard` / `ExpenseReturnService` / `ExpenseResubmissionService` 与两个
   端点后，本票 7/7 通过。转绿过程中修正两处测试自身问题：编号断言的 Long/BigDecimal
   辅助方法分离；重提请求改用 PUT 发送。
3. code-review 双轴（Standards + Spec）审查后无代码修改，结论与未采纳依据见 Answer。
4. 最终 `mvn clean verify`：`Tests run: 338, Failures: 0, Errors: 0`，`BUILD SUCCESS`
   （基线 331 + 本票 7）。
