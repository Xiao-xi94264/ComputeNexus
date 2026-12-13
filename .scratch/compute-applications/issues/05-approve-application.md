# 05 批准算力申请并同时占用两级预算

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/02

## 目标

在一个事务中批准待审批申请、占用两级额度并写预算流水。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

审批动作、两级预算事务、验收。

## 验收标准

- [x] 负责人批准时，最新的团队可用预算和项目剩余额度均足够才进入已批准，批准金额等于申请金额。
- [x] 任一额度不足时返回 INSUFFICIENT_BUDGET，查询显示申请保持待审批且两级占用及流水均未变化。

## Answer

实现提交：`7e181e9`（`compute-applications-05: 实现批准待审批申请并同时占用两级预算`）。
工作树基于 `compute-applications-03`=`3111a2d`（7-3 已通过全量测试的拒绝分支），迁移基线止于
V15。部署时由 Flyway 执行 `V16__create_budget_transaction.sql` 建预算流水表，无手工步骤。

### 开工前确认的口径与依据

1. 批准金额取申请金额（规格 2.1「以申请金额为批准金额」），不重算报价；报价重核与过期
   提示留给 7-6。
2. 校验顺序先团队可用预算（团队总预算 − 已确认支出 − 已占用），再项目剩余额度
   （项目上限 − 已确认支出 − 已占用）。依据规格复核清单「团队额度先于项目额度」与团队
   预算规格第 2 节「重新校验两项额度」；两类余额都按审批时最新值计算。
3. 额度不足统一返回 `409 INSUFFICIENT_BUDGET`（算力申请规格第 4 节 decisions 行）；团队与
   项目分别给出原因文案，便于区分拦截点。
4. 批准时不重复校验币种：提交入口已按团队币种拒绝 `CURRENCY_MISMATCH`
   （`ApplicationSubmissionService`），待审批申请的金额与团队预算同币种。
5. 批准原因可选，填写则随审批记录保存；规格 2.1 只要求拒绝与退回记录原因（沿用 03 票口径）。
6. 操作编号沿用 03 票自定口径：每次审批动作生成一个 UUID，审批记录按其唯一；预算流水按
   团队预算规格第 3 节的「操作编号 + 预算对象」唯一。
7. 负责人自审照记 `ownerSelfReview`（审批人等于申请人时为真），专项验收留给 7-11。

### 事务与并发

- `ApplicationDecisionService#decide` 为单一事务。批准分支先以 `SELECT ... FOR UPDATE` 锁定
  团队预算行、再锁定项目预算行，固定「团队先于项目」的加锁顺序，既让竞争同一团队额度的
  审批排队读取彼此提交后的最新余额，也避免两笔审批交叉持锁。
- 两项额度都通过后才写入：`approveIfPending` 用数据库谓词
  （`WHERE id = ? AND status = 'PENDING_APPROVAL'`）一次写入已批准状态与批准金额，返回 0
  行说明状态已被并发改变（含重复批准），按 `409 INVALID_TRANSITION` 整体回滚。
- 同一事务内继续同额增加两级占用、写审批记录、写两条共用同一操作编号的流水。任一环节
  抛异常（含占用更新 0 行）都回滚：申请仍待审批、两级占用与流水保持原值（ADR 0016–0017）。
- 并发竞争专项验收（两笔审批争用同一预算）留给 6-5；本票以固定加锁顺序与状态谓词保证
  不出现重复占用，不新增并发测试。

### 接口与响应

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/applications/{applicationId}/decisions` | 决策共用入口，本票接线批准分支。200 返回处理后的申请、本次审批记录与批准金额 |

批准成功时 `application.status=APPROVED`、`application.approvedAmount` 与响应 `approvedAmount`
均等于申请金额；审批记录含 `action=APPROVE`、审批人、批准金额、操作编号与自审标记。已有
拒绝动作保留：`REJECT` 仍要求原因并流转已拒绝，`RETURN` 仍返回 `422 INVALID_INPUT`（7-4）。

### 数据

`V16__create_budget_transaction.sql` 建预算流水表 `budget_transaction`：编号、操作编号、团队、
项目、算力申请、预算对象、变动类型、变动前、变动后、记录时间（团队预算规格第 3 节）。
主键唯一，另有 `(operation_no, budget_object)` 唯一约束；金额列宽 `DECIMAL(14, 2)` 与两级
预算表一致，变动前后按该精度保存。索引按团队与记录时间翻页、按算力申请回查一次变动的
两行。`BudgetChangeType` 取规格第 2 节的占用、释放、结算、更正，本票只写 `OCCUPY`；
`BudgetObject` 取 `TEAM` / `PROJECT`。

### 范围与已知边界

- 报价重核与过期提示（7-6）、负责人自审专项（7-11）、并发竞争专项验收（6-5）不在本票。
- 预算流水的费用登记、费用更正关联列与对应外键留给费用登记规格的票追加；已批准取消的
  释放流水、费用确认的结算流水同样由后续票接线，本票不提前建列（V16 注释已写明）。
- 基线时间夹具修复随实现提交：`ApplicationSubmissionTest` 与 `ApplicationDecisionTest` 的
  报价到期固定值 `2026-12-13T08:00` 已过，导致 02/03 的 8 条测试在提交入口返回
  `409 QUOTE_UPDATE_REQUIRED`，与本票改动无关。改为远期固定值 `2030-12-31T08:00`，未改
  任何断言，核验时间仍按库内固定值 `2026-12-12T08:00` 断言。
- `ApplicationDecisionTest` 移除「APPROVE 返回 422 暂未支持」的旧断言（本票已接线，改由
  `ApplicationApprovalTest` 覆盖批准与重复批准），`RETURN` 的 422 断言保留。

### 验收证据

`ApplicationApprovalTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；待审批申请由 02
票真实提交入口准备，两级预算由夹具配置）：

1. 批准成功（`#approvalOccupiesBothBudgetsAndWritesPairedTransactions`）
   - 负责人 `POST /applications/{id}/decisions`（APPROVE）→ 200：`approvedAmount=1894.00`
     等于申请金额，`application.status=APPROVED`、`application.approvedAmount=1894.00`；
     审批记录 `action=APPROVE`、`approverAccountId=负责人`、`approvedAmount=1894.00`、
     非空操作编号、`ownerSelfReview=false`。
   - 数据库：`compute_application.status='APPROVED'`、`approved_amount=1894.00`；
     `approval_record` 1 行且 `action`/`reason` 与响应一致（批准无原因时为空）。
   - `team_budget.occupied_budget` 与 `project_budget.occupied_budget` 各增加 1894.00 一次。
   - `budget_transaction` 2 行、同一 `operation_no`：`budget_object` 分别为 `TEAM` 与
     `PROJECT`，`change_type=OCCUPY`，`amount_before=0.00`、`amount_after=1894.00`，
     团队、项目与申请编号一致，记录时间非空。
   - 预算查询复用既有入口：团队 `occupiedBudget=1894.00`、`availableBudget=8106.00`；
     项目 `occupiedBudget=1894.00`、`remainingLimit=3106.00`。详情接口显示 APPROVED、
     批准金额与 1 条审批记录（操作编号一致）。
2. 团队额度不足（`#teamBudgetShortfallIsCheckedBeforeProjectLimitAndLeavesEverythingUntouched`）
   - 团队 1000.00、项目 500.00，申请 1894.00 → 409 `INSUFFICIENT_BUDGET`，原因含「团队」，
     证明先校验团队可用预算。
   - 申请仍 `PENDING_APPROVAL`、`approved_amount` 为空；`approval_record` 与
     `budget_transaction` 均 0 行；两级占用仍为 0。
3. 项目额度不足（`#projectLimitShortfallKeepsApplicationPendingAndBudgetUntouched`）
   - 团队 10000.00、项目 1000.00 → 409 `INSUFFICIENT_BUDGET`，原因含「项目」；状态、
     批准金额、审批记录、流水与两级占用全部保持原值。
4. 重复批准（`#repeatedApprovalIsRefusedWithoutDoubleOccupation`）
   - 首次 200 后再次 APPROVE → 409 `INVALID_TRANSITION`；状态仍 `APPROVED`、批准金额不变，
     `approval_record` 仍 1 行，`budget_transaction` 仍 2 行且操作编号仍为首次值，两级占用
     仍只记一次 1894.00（无重复占用）。
5. 已拒绝不能批准（`#rejectedApplicationCannotBeApproved`）
   - 先 REJECT → 200（保留既有拒绝分支），再 APPROVE → 409 `INVALID_TRANSITION`；状态仍
     `REJECTED`、`approved_amount` 为空、审批记录仍 1 行、流水 0 行、两级占用 0。
6. 复用审批门禁（`#approvalReusesDecisionAccessGuard`）
   - 未登录 401 `AUTH_REQUIRED`；申请人本人 403 `FORBIDDEN`；其他团队负责人与无团队身份
     404 `APPLICATION_NOT_FOUND`。全部失败后申请仍待审批，无占用、无流水。

## TDD 证据

1. 红灯：先在基线 `3111a2d` 的临时工作树只运行新增验收测试，结果
   `Tests run: 6, Failures: 0, Errors: 6`，6 条均在 `@BeforeEach` 报
   `BadSqlGrammarException ... [DELETE FROM budget_transaction]`（V16 未建，预算流水表不存在），
   与 03 票「表不存在即红」的形态一致。
2. 绿灯：实现 V16 迁移、`BudgetObject`/`BudgetChangeType`/`BudgetTransaction`、
   `BudgetOccupationRepository`（`FOR UPDATE` 加锁 + 同额占用）、
   `BudgetTransactionRepository`、`approveIfPending` 状态谓词与批准分支后，6 条全绿。
3. code-review（Standards 与 Spec 两轴）：按 `AGENTS.md`、`docs/agents/domain.md`、
   `GLOSSARY.md` 与 smell 基线审查改动，并对照算力申请规格 2.1/3/4、团队预算规格 2/3 与
   ADR 0016–0017 核对行为。无硬性违规；两处判断项已记录并保留：`BudgetChangeType` 的
   `RELEASE`/`SETTLE`/`CORRECTION` 属规格第 2 节取值集合、本票只写 `OCCUPY`（与 03 保留
   `CANCEL` 枚举同一处理），V16 不提前建费用侧关联列。审查未改动实现。
4. 复测：`mvn clean verify` 全量 **244 个测试，0 失败，0 错误，BUILD SUCCESS**
   （基线 238 + 本票 6）。
