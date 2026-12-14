# 04 在租借记录中回查费用更正

Type: task
Status: resolved
Blocked by: foundation/06, team-rental-history/03, expense-reporting/07

## 目标

在同一条租借记录内保留原金额和更正轨迹。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

团队租借记录更正展示和明细、验收。

## 验收标准

- [x] 做完一次费用更正后，一次详情查询同时返回原确认金额、更正差额、当前金额及原因。

## Answer

- 基线 `1f44df44359229f1862d35c0db64099f09c45fb1`（main，已集成 9-3；该提交上 `mvn -B clean verify` 通过 406 项）。本票声明的三张前置票在基线中均为 `resolved`：`foundation/06`、`team-rental-history/03`、`expense-reporting/07`。
- 实现提交 `6f02015e36b5287d9b90211f958adc934c69ff95`。
- 审查修复 `c40aa07f8ff978bfe829d3ae1a7a56ffb0f4c476`：补多笔更正的顺序与差额衔接用例，补更正流水与更正记录的编号关联断言，并把两级预算的已确认支出在每个用例前复位到 75.00。
- 工作树为独立分支 `team-rental-history-04`，从 main 的 9-3 提交开出；未改动 main，未 reset、未 amend、未 push。

### 入口与返回

`GET /api/v1/teams/{teamId}/rental-history/{applicationId}` 的路径、状态码与错误码均不变，只在 `expense` 子对象上增补两项，9-3 已验收的字段原样保留（与并行票 9-5 不冲突）：

| 字段 | 来源 |
| --- | --- |
| `expense.confirmedAmount` | 原确认金额，取登记的实际费用（8-7 的 `originalConfirmedAmount`） |
| `expense.currentAmount` | 当前金额，等于原确认金额加各笔有效差额（8-7 的 `currentAmount`） |
| `expense.corrections` | 各笔更正：`correctionId`、`operationNumber`、`amountBefore`、`amountAfter`、`difference`、`reason`、`recordedAt`，按写入顺序 |
| `expense.releasedAmount`、`expense.operationNumber`、`expense.confirmedAt` | 保持结算时固化的值，更正不改写 |

金额与更正直接取 8-7 的 `ExpenseQueryService.detailOf`，费用明细与凭证也随之一处装配：`原确认金额 + Σ差额` 只在 8-7 计算，详情不另写一份算术。尚未结算时 `confirmedAmount`、`currentAmount`、`corrections` 一律省略，不返回空值或空数组。

### 权限

沿用 9-3 的 `RentalHistoryAccessService.requireDetailRecord`，本票不改判定：普通成员查本人记录得到同一份费用结果（含更正记录与原因），`budgetTransactions` 仍整体省略；负责人按所属团队范围查看，另得预算流水。

更正原因对普通成员可见的依据是三处相互印证的规格条文：第 2 节「已结算」行的触发者是第 1 节允许的用户（含普通成员查本人），流转结果为「返回确认金额、释放额度、更正记录及当前金额」；第 3 节把费用更正记录的用途定为「回查原因和前后金额」；第 4 节详情行写「普通成员可见本人凭证与费用结果」。据此原因随更正记录返回本人，不另做裁剪。

更正记录不返回确认人编号：规格第 3 节列出的可回查项为变动前、变动后、差额、原因、操作编号，不含确认人。更正编号与记录时间属投影选择，规格第 3 节已写明「查询投影和去重口径为自定，待复核」。

### 不越界

- 不新增迁移，`mvn clean verify` 后 Flyway 仍校验 25 个迁移。
- 详情仍是纯读取：读取前后登记、更正记录、预算流水与两级预算逐字段相同（测试逐项比对），不产生团队订单、第三方订单、占用或支付。
- 不改列表接口、不改 9-3 的申请、快照与审批字段，也不返回 9-5 的模拟业务数据标记。

### 审查后保留的判断项

- `confirmedAmount` 不改名为 `originalConfirmedAmount`：9-3 已把该字段定为原确认金额并验收，本票要求保留现有详情字段，改名会破坏已验收的响应契约；语义写进 DTO 注释。
- `expense` 的身份与登记字段仍从 `Expense` 取，只有结算金额与更正取自 `ExpenseDetail`：`Expense` 是这些字段的落库来源，`ExpenseDetail` 是它的投影，反过来取会引入第二来源。
- `corrections` 保留 `correctionId` 与 `recordedAt`：便于把更正记录与同编号流水对齐，且投影口径为自定。
- 更正后的释放额度不在本视图重算：`releasedAmount` 是结算时固化值（本票要求保留原结算的释放额度），更正带来的释放已体现在同编号的两条 `CORRECTION` 流水里，因此当前金额 60.00 与释放额度 25.00 不构成对 100.00 的余额核对式。
- 普通成员仍得到 `operationNumber`：它是记录定位键，不是流水内容；预算流水字段本身已整体省略，且 9-3 已对普通成员返回审批记录的操作编号。
- 测试夹具的 `insert`/`columns`/`request`/`send`/`data` 沿用各测试类自带一份的既有写法，与 9-3 的保留项一致。
- 未改 `GLOSSARY.md`：`原确认金额`、`当前金额` 沿用 8-7 已使用的称谓与口径，本票不引入新术语，且只提交本票路径。

### 验收证据

`RentalHistoryExpenseCorrectionTest` 使用真实内嵌 Tomcat、H2 与 Flyway，全部走正式 HTTP 入口：注册与登录走 `/api/v1/auth/*`，成员添加走 `/api/v1/teams/{id}/members`，已确认 75.00 的结算由数据库夹具准备，更正走 8-7 的 `POST /api/v1/expenses/{id}/corrections`，读取走本票的详情入口。

| 场景 | 验收结果 |
| --- | --- |
| 确认 75.00 后更正为 60.00，负责人一次详情查询 | 200，`confirmedAmount` 75.00、`currentAmount` 60.00、`releasedAmount` 25.00、`operationNumber` 仍为原结算的 `op-corr-settle`；`corrections` 1 条：差额 -15.00、原因「第三方账单减免 15.00」、变动前 75.00、变动后 60.00、操作编号 `op-corr-down`；两级各一条 `CORRECTION` 流水，同编号并带 `expenseCorrectionId`，变动前 75.00、变动后 60.00 |
| 同一记录由普通成员（本人）查询 | 200，原确认 75.00、当前 60.00、更正差额与原因齐全；响应不含 `budgetTransactions` |
| 已结算但无更正 | 200，`corrections` 为空数组，`currentAmount` 等于 `confirmedAmount` 75.00 |
| 已登记未结算 | 200，只返回 `actualAmount` 75.00 与状态；不含 `confirmedAmount`、`currentAmount`、`corrections` |
| 同队其他成员、跨团队负责人、未登录 | 404 `RENTAL_RECORD_NOT_FOUND`；404 响应不回显更正原因；未登录 401 `AUTH_REQUIRED` |
| 读取后账本 | 负责人与成员各读一次后，登记、更正记录、预算流水与两级预算与读取前逐字段相同 |
| 多笔更正 | 75 → 60 → 80：`corrections` 2 条按写入顺序，差额 -15.00 与 +20.00，后一笔变动前等于前一笔变动后，`currentAmount` 80.00，`confirmedAmount` 仍 75.00 |

## TDD 证据

1. 红灯：先写 `RentalHistoryExpenseCorrectionTest` 的三个用例，运行 `mvn -B -Dtest=RentalHistoryExpenseCorrectionTest test`，详情尚无新字段，失败于 `expected: 60.00 but was: 0`（已有更正时的当前金额）与 `expected: 75.00 but was: 0`（无更正时的当前金额）。
2. 绿灯：加入 `RentalHistoryExpenseCorrectionView`、`RentalHistoryExpenseView` 增 `currentAmount` 与 `corrections`、`toExpenseView` 改走 8-7 的 `detailOf` 后，3 项通过。
3. 变异（权限口径）：把 `corrections` 临时改成 `!ownerScope ? null : …`（仅负责人可见）复跑，成员用例的「更正记录 1 条」断言失败，证明本人可见更正的断言对裁剪行为敏感、非恒真；还原后通过。
4. 全量：`mvn -B clean verify` → **409 个测试，0 失败，0 错误，0 跳过，BUILD SUCCESS**（基线 406 + 本票 3）。
5. 双轴 `code-review`（Standards 与 Spec 各自独立上下文并行）：采纳 2 项，即补多笔更正用例（顺序、差额衔接、当前金额累加）与补更正流水同编号关联断言；规格轴另指「票未记录验收」，由本次提交补齐。保留 7 项判断并计入上文。
6. 变异（多笔投影）：把 `corrections` 临时收成 `limit(1)` 复跑，多笔用例在 `hasSize(2)` 失败，证明该断言对投影条数敏感、非恒真；还原后通过。
7. 复测：审查修复后 `mvn -B clean verify` → **410 个测试，0 失败，0 错误，0 跳过，BUILD SUCCESS**。
