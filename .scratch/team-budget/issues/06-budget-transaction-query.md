# 06 负责人回查团队及项目预算流水

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/05

## 目标

支持负责人按所属团队、项目或算力申请查阅预算变动。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

预算流水查询、列表呈现、验收。

## 验收标准

- [x] 负责人按算力申请查询，响应包含对应团队和项目的变动，同一操作编号关联两级记录。
- [x] 普通成员查询预算流水入口时返回权限拒绝。

## Answer

实现提交：`52ec857`（`team-budget-06: 实现负责人回查团队及项目预算流水`）。
工作树基于 `main`=`ad6ea11`（已集成并通过全量测试），开工前确认 V16
`V16__create_budget_transaction.sql` 与 7-5 的批准占用流程均已合入：批准在同一事务内
流转状态、同额占用两级预算，并以同一操作编号写团队与项目两条流水，本票只在其上补读取。
迁移基线仍止于 V16，本票不新增迁移，部署无手工步骤。

### 开工前确认的口径与依据

1. 读取范围只限所属团队负责人，复用 `TeamBudgetAccessGuard#requireLedgerAccess`
   （01 票已按规格第 4 节落地）：有效成员 403 `FORBIDDEN`，其他团队负责人、无团队身份、
   平台管理员与不存在的团队统一 404 `TEAM_NOT_FOUND`，不区分「不存在」与「无范围」。
2. 入参校验先于范围判定：团队编号、项目编号、算力申请编号非正整数或分页参数越界返回
   400 `INVALID_INPUT`，此时不读取任何流水（规格第 4 节本行列出 404 `TEAM_NOT_FOUND`
   与 400 `INVALID_INPUT`）。
3. 项目与算力申请按可选过滤条件处理，不校验目标存在或归属：团队范围始终由路径上的团队
   限定，因此其他团队的项目或申请编号只得到空页，不返回 `PROJECT_NOT_FOUND`，也不泄露
   记录是否存在。依据规格第 4 节本行只列上述两个错误码，以及
   `GET /teams/{编号}/applications` 对 `projectId` 的既有筛选口径（同一规则不另加错误码）。
4. 排序为记录时间倒序、同时间按编号倒序（自定，待复核）：与 V16 的
   `idx_budget_transaction_team_recorded`（`team_id, recorded_at DESC, id DESC`）一致，
   并使成对流水与翻页结果稳定可复现；依据规格第 5 节分页自定项与既有列表约定。
5. 分页沿用 `PageQuery`/`PageResponse`：页码从 1，默认 20 条，单页最多 100 条，
   非法取值 400 `INVALID_INPUT`（规格第 5 节）。
6. 两个筛选同时给出时取交集（判断项）：规格第 4 节写「可选项目或算力申请」，实现按 AND
   组合，语义是「该项目的、由该申请触发的流水」，未新增拒绝分支。
7. 团队存在但尚未配置预算时返回 200 空页，不返回 `BUDGET_NOT_FOUND`：流水为空与预算
   未配置是两件事，规格第 4 节本行也未列出该错误码。
8. 「费用登记」「费用更正记录」两列尚未建表（7-5 已注明由费用登记规格的票追加），本票响应
   只返回已存在字段，不提前建列、不返回空位字段（规格第 3 节该行字段在列落地后补齐）。

### 接口与响应

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| GET | `/api/v1/teams/{teamId}/budget-transactions` | 负责人回查所属团队流水；`projectId`、`computeApplicationId` 可选筛选，`page`、`pageSize` 可选分页。200 返回 `items`、`page`、`pageSize`、`totalItems`、`totalPages` |

每条记录保留预算对象、变动前后值与操作编号：`transactionId`、`operationNumber`、`teamId`、
`projectId`、`computeApplicationId`、`budgetObject`（`TEAM`／`PROJECT`）、`changeType`
（本票为 `OCCUPY`）、`amountBefore`、`amountAfter`、`recordedAt`。同一次批准的两条记录
`operationNumber` 相同，按 `computeApplicationId` 回查即得到可核对的两级变动
（团队 `0.00 → 1894.00`、项目 `0.00 → 1894.00`）。

### 数据

只读取 `budget_transaction`：`BudgetTransactionRepository` 新增
`findTeamTransactions`／`countTeamTransactions`（团队恒定的动态筛选 + `LIMIT/OFFSET`），
写入路径未改动，未新增迁移、索引或列。

### 范围与已知边界

- 只实现读取：不新增写入入口，不接入费用登记、费用更正、释放等后续流水。
- 测试源集内的流水门禁探针 `BudgetGateTestController` 按该类 javadoc 约定在 06 落地时删除，
  `TeamBudgetAccessTest` 的流水断言改打正式入口（未登录 401、成员 403、跨团队 404 全数保留）。
- 计数与取页为两次查询、不在同一快照内，并发写入时 `totalItems` 与当页条目可能略有出入；
  沿用既有 `ComputeApplicationQueryService` 的口径，规格未定义读取一致性。
- 编号解析在本入口保留一份私有实现：`ApplicationRequestParser#positive` 返回 422
  `APPLICATION_INVALID_INPUT`，直接复用会改变本入口按规格第 4 节的 400 `INVALID_INPUT` 口径。

### 验收证据

`BudgetTransactionQueryTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；流水全部由
05 票的真实批准入口生成）：

1. 负责人按算力申请回查（`#ownerReadsPairedTransactionsOfOneApprovedApplication`）
   - 成员真实提交、负责人真实批准后 `GET /teams/{teamId}/budget-transactions?computeApplicationId=`
     → 200，`totalItems=2`、`page=1`、`pageSize=20`。
   - 两条记录 `operationNumber` 相同且等于批准响应中的操作编号，`teamId`／`projectId`／
     `computeApplicationId` 与本次批准一致，`changeType=OCCUPY`，`amountBefore=0.00`、
     `amountAfter=1894.00`，`recordedAt` 非空，`budgetObject` 恰为 `TEAM` 与 `PROJECT`。
2. 权限与范围（`#memberAndOtherTeamOwnerCannotReadLedger`）
   - 未登录 401 `AUTH_REQUIRED`；普通成员 403 `FORBIDDEN`；其他团队负责人与无团队身份
     404 `TEAM_NOT_FOUND`；团队编号不存在 404 `TEAM_NOT_FOUND`；失败响应不含 `operationNumber`。
   - 拒绝后负责人仍读到 2 条流水，读取失败不改数据。
3. 跨团队隔离（`#ledgerIsScopedToOwnTeamEvenWhenAnotherTeamHasItsOwnTransactions`）
   - 两个团队各批准一笔后，本团队查询只有本团队 2 条，另一团队的操作编号不出现；
     用本团队路径按另一团队的项目筛选得到 `totalItems=0` 空页，不报错、不泄露。
4. 过滤（`#projectFilterReturnsOnlyThatProjectsTransactions`）
   - 三次批准（项目 A1 一次、A2 两次）共 6 条；按 A1 筛选 2 条且 `computeApplicationId`
     全为该次批准；按 A2 筛选 4 条；A2 + 该申请组合筛选 2 条；不存在的项目编号 0 条。
5. 分页（`#paginationCoversEveryTransactionExactlyOnce`）
   - 6 条流水、`pageSize=2`：`totalPages=3`，三页各 2 条，编号合起来 6 条且无重复，
     与库内 `budget_transaction` 计数一致；`page=4` 返回空页且 `totalItems=6`、`totalPages=3`。
6. 入参（`#invalidParametersAreRejectedWithoutReadingTransactions`）
   - `page=0/-1/abc`、`pageSize=0/101/abc`、`projectId=abc/0`、
     `computeApplicationId=-1/abc`、路径团队编号 `abc/0` 全部 400 `INVALID_INPUT`，
     失败响应不含流水字段，拒绝后库内流水仍为 2 条。

`TeamBudgetAccessTest`（01 票）6 条同步改打正式入口，仍全绿：未登录 401、成员读流水 403、
其他团队负责人与平台管理员 404、负责人空页 200。

## TDD 证据

1. 红灯（首条切片）：先只写 `#ownerReadsPairedTransactionsOfOneApprovedApplication`，
   真实批准已生成两条流水，但 06 入口仍由测试探针返回空页，运行结果
   `Tests run: 1, Failures: 1`，断言 `expected: 2L but was: 0L`（`totalItems`），
   说明红在「读不到流水」而不是「接口不存在」。
2. 红灯（过滤/分页/入参切片）：补 4 条用例后，把查询临时收缩为第一条用例所需的最小实现
   （固定 `page=1,pageSize=20`、忽略两个筛选）再运行，结果 `Tests run: 6, Failures: 4`：
   跨团队筛选 `expected 0L but was 2L`、项目筛选 `expected 2L but was 6L`、
   分页 `expected 3 but was 1`、入参 `expected 400 but was 200`，
   证明新增断言对行为敏感、非恒真。
3. 绿灯：新增 `BudgetTransactionListItem`、仓储回查与计数、`BudgetTransactionQueryService`、
   控制器入口，并删除测试探针后，6 条全绿；`TeamBudgetAccessTest` 6 条全绿。
4. code-review（Standards 与 Spec 两轴，各自独立上下文并行）：按 `AGENTS.md`、
   `docs/agents/domain.md`、`GLOSSARY.md`、`docs/adr/0005`、`0015–0017` 与团队预算规格
   第 2、3、4、5 节核对。采纳并修复 4 项：DTO 补 `@JsonInclude(NON_NULL)`（与既有 DTO
   一致）、`TeamBudgetAccessTest` 过期注释（「本票不建流水表」）、测试登录补会话非空断言、
   补未登录 401 与不存在团队 404 两条断言。保留 3 项判断并计入上文边界：编号解析的第三份
   私有实现（复用会改错误码）、`count`/`find` 两次查询不在同一快照、两筛选按 AND 组合。
5. 复测：`mvn clean verify` → **265 个测试，0 失败，0 错误，BUILD SUCCESS**
   （基线 259 + 本票 6）。
