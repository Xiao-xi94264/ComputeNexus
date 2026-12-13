# 05 并发审批竞争预算时按最新额度处理

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/05

## 目标

验证审批事务在多个申请竞争共享额度时仍按最新的两级余额判断。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

审批并发约束、两级预算事务、验收。

## 验收标准

- [x] 对于两笔分别足够但合计超额的待审批申请，并发发出批准请求，只有先成功占用的一笔批准。
- [x] 数据库查询显示另一笔仍待审批，两级预算只增加成功的一笔占用，没有失败请求的新增流水。

## Answer

验收提交：`156b5b7`（`team-budget-05: 新增并发审批竞争共享额度的验收测试`，1 个文件、500 行）。
基线为 `main`＝`ad6ea11`（第一批已集成、268 项测试通过）。经需求方确认，先并入已 resolved 的
`compute-applications-06`（`ed17244`，报价重核）形成合并提交 `09ac6a9`，再只做本票；本票分支
`team-budget-05`，除该合并外不含其他票的改动。无迁移新增，部署无需手工步骤。

**结论：现有实现已满足本票，未改生产代码。** `ApplicationDecisionService#approve` 在单一事务内
先经 `BudgetOccupationRepository#lockTeamBudget` 锁团队预算行（`SELECT ... FOR UPDATE`）、再锁
项目预算行，两项额度按锁定后读到的最新值校验；通过后用 `approveIfPending` 的数据库状态谓词
写入已批准与批准金额，同一事务内同额增加两级占用、写审批记录、写两条同一操作编号的流水。
7-5 的「团队先于项目」加锁顺序与 7-6 的报价重核调用位置（批准分支首句，先于任何预算读取与
写入）均未改动。

### 验收证据

新增 `ConcurrentBudgetApprovalTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级）。两笔
待审批申请都由 compute-applications/02 的真实提交入口产生，因此都带快照与有效报价快照。

1. 不同项目竞争同一团队余额
   （`#concurrentApprovalsForDifferentProjectsOnlyOneOccupiesSharedTeamBudget`）
   - 夹具：团队总预算 3000.00；项目一、项目二上限各 5000.00；两笔各 1894.00（单笔可批，
     合计 3788.00 超过共享额度）。
   - 同步起跑两笔批准 → 恰好一笔 200，另一笔 409 `INSUFFICIENT_BUDGET`，原因指出团队余额。
   - 成功侧：`approvedAmount=1894.00` 等于申请金额；`compute_application.status=APPROVED`、
     `approved_amount=1894.00`。
   - 失败侧：仍 `PENDING_APPROVAL`、`approved_amount` 为空。
   - 库内两级占用：`team_budget.occupied_budget=1894.00`（只记一次）；成功项目
     `project_budget.occupied_budget=1894.00`，失败项目仍 0.00。
   - 审批记录 1 行且只属于成功请求：`action=APPROVE`、`approver_account_id=负责人`、
     `owner_self_review=false`、`approved_amount=1894.00`；失败请求 0 行。
   - 流水 2 行、同一 `operation_no` 且与该审批记录一致：`budget_object` 为 `TEAM`/`PROJECT`，
     `change_type=OCCUPY`、`amount_before=0.00`、`amount_after=1894.00`，
     `compute_application_id` 均为成功请求；失败请求 0 行，全表恰 2 行。
   - 正式查询入口复核：团队 `occupiedBudget=1894.00`、`availableBudget=1106.00`。
2. 团队余额充足、同项目额度不足（`#concurrentApprovalsInSameProjectOnlyOneOccupiesProjectLimit`）
   - 夹具：团队总预算 10000.00；同一项目上限 3000.00；两笔各 1894.00。
   - 同步起跑 → 恰好一笔 200，另一笔 409 `INSUFFICIENT_BUDGET` 且原因指出项目剩余额度；
     团队余额扣掉成功一笔后仍有 8106.00，拦截点确实在项目层。
   - 库内：团队 1894.00、项目 1894.00，各只记一次；审批记录与两条同操作编号流水只属于成功
     请求；项目查询 `remainingLimit=1106.00`。

### 并发方法

两条 HTTP 请求在同一个 `CyclicBarrier` 上就绪后同时发出，由服务器为每个请求开启独立数据库
事务；不使用 sleep 或任何固定等待时间制造先后。谁先成功由数据库行锁决定，用例不预设赢家，
按响应状态区分成功与失败的一笔。

### 与规格的偏差

- 团队预算规格第 6 节场景 2 的「团队预算流水查询」入口属 team-budget/06，本轮未实现；验收改为
  直接核对 `budget_transaction` 表，其表结构与「操作编号 + 预算对象」唯一约束同规格第 3 节。
- 「团队额度先于项目额度校验」无法在本场景证明：两个项目上限各自足以容纳本笔，任一顺序都会
  先通过项目检查。该顺序仍由 `ApplicationApprovalTest#teamBudgetShortfallIsCheckedBeforeProjectLimit...`
  覆盖（团队与项目同时不足，原因指向团队），且本次并入的 06 分支测试全部通过，行为未回归。

### 已知边界

- 7-6 报价重核的专项用例（到期、涨价、换币种、快照卡数）属 compute-applications/06，本票不重复；
  并入后其 9 条测试在全量 `verify` 中通过，证明本票未破坏「先核对报价、再读预算」的顺序。

## TDD 证据

1. 首轮：新增 2 条验收在现有实现上先跑，`Tests run: 2, Errors: 2`，均为本人验收脚本的 SQL
   缺陷——`SELECT operation_number FROM approval_record` 的列名应为 `operation_no`。改正列名后
   2 条通过，**生产代码未改一行**。如实记录：这不是实现红灯，失败原因是验收脚本自身写错。
2. 敏感性验证（证明用例能抓住竞态、且两条请求确实在同一窗口并发）：临时移除
   `BudgetOccupationRepository#lockTeamBudget` 的 `FOR UPDATE` 重跑 → `Tests run: 2, Failures: 1`，
   不同项目用例在 `[应恰好有一笔返回 200] Expected size: 1 but was: 2` 失败，即两笔都批准、
   团队占用 3788.00 超额。随后恢复原 SQL，`git diff -- src/main` 为空。该反证同时说明两笔请求
   确实并发读到同一余额，补足了「服务端是否真的重叠」的观测点。
3. code-review（Standards 与 Spec 两轴）后修订：票号引用改为 `compute-applications/02`；修正
   两处把「失败原因指向团队」误当「团队先于项目校验」的过度断言；补审批动作、审批人、批准
   金额、自审标记与两级额度查询接口的核对；复用 `support/AccountSessionFixture` 去掉重复的
   注册/登录；删除未使用的方案序号机制。审查未要求改生产代码。
4. 复测：`mvn -o clean verify` **270 项测试，0 失败，0 错误，BUILD SUCCESS**（基线 268 + 本票 2）。
   本类累计 7 次运行全部 2/2 通过：修订前 2 次（单类 1 次 + 全量 `verify` 1 次），修订后连续
   5 次（单类 4 次 + 全量 `verify` 1 次）。
