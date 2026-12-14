# 03 回查算力申请、审批和费用结算详情

Type: task
Status: resolved
Blocked by: foundation/06, team-rental-history/02, expense-reporting/04, team-budget/06

## 目标

从所属团队记录详情回查快照、审批和费用结算。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

团队租借记录详情、关联读取及验收。

## 验收标准

- [x] 团队负责人一次查询能看到原快照、审批、费用凭证与可关联的预算流水。
- [x] 普通成员查询本人记录可看到自己的费用结果，响应不暴露完整团队预算流水。

## Answer

- 基线 `b27cc7192c9f844dbe725b760b1e3343a2a43507`（main，已集成 9-2）。本票列出的四张前置票在基线中均为 `resolved`：`foundation/06`、`team-rental-history/02`、`expense-reporting/04`、`team-budget/06`。
- 实现提交 `b0027e5781ecca6a605f2c024ddd07adbde2d561`。
- 审查修复 `681232cf52027c10d7de921a02943851536721ed`：响应类型统一到 `RentalHistory*` 前缀，费用明细与凭证的装配收敛到 DTO 的单一映射，编号解析去掉重复实现，负责人恒得流水字段、普通成员省略。
- 工作树为独立分支 `team-rental-history-03`，从 main 的 9-2 合入点开出，未改动 main。

### 入口与返回

`GET /api/v1/teams/{teamId}/rental-history/{applicationId}`，接在既有 `RentalHistoryController` 上，只读。成功 `200` + `Result<RentalHistoryDetail>`：

| 部分 | 字段 | 来源 |
| --- | --- | --- |
| 算力申请 | `applicationId`、`teamId`、`projectId`、`projectName`、`applicantAccountId`、`applicantUsername`、`handlerAccountId`、`offerId`、`requestedAmount`、`approvedAmount`、`currency`、`rentalDurationHours`、`status`、`recordedAt` | `compute_application` 联查项目名称与申请人用户名 |
| 适用快照 | `snapshot`：`ApplicationSnapshotView` | `application_snapshot` 的适用版本（未被变更引用或其变更已批准的最新一版） |
| 审批记录 | `approvalRecords`：`ApplicationApprovalRecordView`，按记录时间与编号升序 | `approval_record` |
| 费用结算结果 | `expense`：登记、明细、凭证、`confirmedAmount`、`releasedAmount`、`operationNumber`、`confirmedAt` | `expense` + `expense_item` + `expense_evidence` |
| 预算流水 | `budgetTransactions`：`BudgetTransactionListItem`，按记录时间与编号升序 | `budget_transaction`，按 `compute_application_id` 关联 |

尚无费用登记时省略 `expense`，由 `expenseStatusLabel` 返回「尚无费用登记」；已有登记时该标记省略，与 9-2 列表项同一字段名与同一取值。

### 权限与编号口径

- 路径团队、记录归属与当前账号权限复用 `RentalHistoryAccessService.requireRecord`。本票只加一层 `requireDetailRecord`：一次解析会话，同时得出有权查看的申请与「是否按所属团队负责人范围查看」，不重复解析身份。
- 拒绝结果：同队其他成员、跨团队负责人、被移除成员、路径团队与记录归属不符一律 `404 RENTAL_RECORD_NOT_FOUND`；未登录 `401 AUTH_REQUIRED`。
- 编号口径按两段分开：团队编号沿用列表入口的路径校验，非法取值 `400 INVALID_INPUT`（与 9-2 记录的「团队编号非法时先返回 400」一致）；申请编号按详情行只声明的 `RENTAL_RECORD_NOT_FOUND` 处理，非法取值与不可见返回同一结果，编号格式不能用来探测记录是否存在。
- 预算流水只对负责人返回：负责人恒得到该字段（没有流水时为空数组），普通成员整体省略。字段是否存在即调用方的范围判据，不与「有范围但无流水」混淆。

### 结算金额与快照口径

- 确认金额取登记的 `actual_amount`，释放额度取结算时固化的 `released_amount`（ADR 0022，V20）。两者只在 `SETTLED` 时有值，待费用确认与待修改只返回登记金额与状态，不按当前批准额度重算——追加预算审批改变额度后，详情仍显示结算当时的值。
- 快照只读 `application_snapshot` 的适用版本，不读当前方案与当前报价，因此报价更新后仍显示提交时保存的内容（ADR 0018）。
- 本票不返回费用更正记录与模拟业务数据标记：前者留给 9-4，后者留给 9-5，不提前返回空位字段。

### 不越界

- 不新增迁移、索引或列，`mvn clean verify` 后验收库仍止于 V25。
- 详情为纯读取：不产生团队订单、第三方订单、额外占用或支付，也不改写申请、费用、预算与流水。
- 审查后保留的判断项：`RentalHistoryDetail` 与 `ApplicationDetail` 的申请字段重复（沿用 9-2「每个功能一套扁平视图」的既有做法，不把两个功能的响应耦合成嵌套结构）；「尚无费用登记」字面量在列表项与详情各存一份（两处各属一个响应类型，为一句展示文案引入共享常量会反向耦合）；测试夹具的 `insert`/`request` 辅助方法沿用各测试类自带一份的既有写法。

### 验收证据

`RentalHistoryDetailTest` 使用真实内嵌 Tomcat、H2 与 Flyway，全部通过正式 HTTP 入口：注册与登录走 `/api/v1/auth/*`，成员添加与移除走 `/api/v1/teams/{id}/members`，申请、快照、审批、费用与流水使用数据库夹具准备。

| 场景 | 验收结果 |
| --- | --- |
| 所属团队负责人一次查询 | 200，返回快照（平台、型号、配置、单价、修订序号、预计总费用）、1 条 `APPROVE` 审批记录（批准金额 100.00、审批人、操作编号）、费用结算结果（确认金额 75.00、释放额度 25.00、2 项明细、1 张凭证）与 4 条预算流水（`OCCUPY` 两条 + `SETTLE` 两条，同操作编号成对，结算两条带 `expenseId`）。无「尚无费用登记」标记 |
| 普通成员查本人记录 | 200，费用结果与凭证齐全（确认金额 75.00、释放额度 25.00、凭证链接），审批记录可见；响应不含 `budgetTransactions`，也不含 `changeType`、`budgetObject`、`amountBefore` 等流水专有字段。同一记录由负责人查询时流水为 2 条 |
| 同队其他成员、跨团队负责人、路径团队不符 | 均 `404 RENTAL_RECORD_NOT_FOUND`。负责人用其他团队的路径读自己的记录同样 404 |
| 被移除成员沿用原会话 | 移除后本人查原团队 `404 RENTAL_RECORD_NOT_FOUND`，原团队负责人仍可读取该记录（200） |
| 未登录 | `401 AUTH_REQUIRED` |
| 编号非法 | 团队编号 `abc` 返回 `400 INVALID_INPUT`；申请编号 `abc` 返回 `404 RENTAL_RECORD_NOT_FOUND` |
| 已批准但未登记费用 | 200，`expenseStatusLabel` 为「尚无费用登记」，无 `expense` 字段，负责人流水为空数组；普通成员同样得到该标记且无流水字段 |
| 报价更新后 | 更新方案配置为 `32 vCPU`、GPU 型号为 `H100` 并新增单价 2.00 的报价后，详情仍显示快照保存的 `16 vCPU`、`A100`、单价 1.00 |
| 已登记未结算 | 200，申请与登记均为 `PENDING_EXPENSE_CONFIRMATION`，登记金额 75.00 与凭证可见，无 `confirmedAmount`、`releasedAmount`，无「尚无费用登记」标记 |
| 已拒绝的申请 | 200，状态 `REJECTED`、审批动作为 `REJECT`、`expenseStatusLabel` 为「尚无费用登记」、负责人流水为空数组、普通成员无流水字段 |

## TDD 证据

1. 红灯（详情主链路）：先写 `ownerReadsSavedSnapshotApprovalsSettlementAndRelatedBudgetTransactions`，运行 `mvn -B -q -Dtest=RentalHistoryDetailTest test`，正式入口尚不存在，`expected: 200 but was: 404`。加入详情 DTO、查询方法、控制器入口与按申请回查流水的仓储方法后通过 1 项。
2. 红灯（成员裁剪）：补 `memberReadsOwnExpenseResultWithoutOwnerOnlyBudgetTransactions`。首轮断言把审批记录自带的操作编号也当成流水专有信息，改为断言 `changeType`/`budgetObject`/`amountBefore` 不出现后通过。随后把流水分支临时收缩为「始终返回流水」复跑，`memberReads...` 失败，证明该断言对裁剪行为敏感、非恒真。
3. 红灯（越权）：补 `rejectsOtherMembersCrossTeamOwnersRemovedMembersAndAnonymousReaders`。随后临时移除 `requireRecord` 中的路径团队过滤复跑，跨团队路径用例失败，证明路径团队归属断言非恒真。
4. 红灯（未登记与快照稳定性）：补 `showsMissingExpenseLabelAndKeepsSavedSnapshotAfterQuoteUpdate`。随后把 `expenseStatusLabel` 临时改为恒空复跑，用例失败，证明标记断言非恒真。
5. 红灯（未结算与真实状态）：补 `showsUnsettledExpenseWithoutSettlementAmountsAndRealStatusOfRejectedRecord`，覆盖规格第 2 节的「已登记未确认」与「已拒绝」两行。随后去掉 `SETTLED` 守卫复跑，`confirmedAmount` 断言失败，证明结算金额只取已保存值的断言非恒真。
6. 绿灯：`mvn -B clean verify` → **406 个测试，0 失败，0 错误，0 跳过，BUILD SUCCESS**（基线 401 + 本票 5），验收库 Flyway 迁移至 V25。
7. 双轴 `code-review`（Standards 与 Spec 各自独立上下文并行）：采纳并修复 4 项——响应类型统一到 `RentalHistory*` 前缀；`ExpenseItemView`/`ExpenseEvidenceView` 增加 `of` 映射并让 `ExpenseQueryService` 同步复用；`parsePositiveId`/`parseRecordId` 去重到共用的 `positiveIdOrNull`；团队编号回到 400 `INVALID_INPUT`、负责人恒得流水字段（空数组）。规格轴另指「未结算与已拒绝记录无验收」，补第 5 条用例。保留 3 项判断并计入上文：详情与 `ApplicationDetail` 字段重复、展示文案两处各存、测试辅助方法各测试类一份。
8. 复测：审查修复后 `mvn -B clean verify` → **406 个测试，0 失败，0 错误，BUILD SUCCESS**。
