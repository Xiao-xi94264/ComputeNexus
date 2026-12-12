# 03 配置和查询项目上限

Type: task
Status: resolved
Blocked by: foundation/06, team-budget/02

## 目标

负责人对已有项目设置上限，所有项目共享团队总预算。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

项目额度配置、查询和验收。

## 验收标准

- [x] 两个项目的上限合计高于团队总预算时，设置可成功，并且团队可用预算不会因为设置上限而下降。
- [x] 试图降低至当前确认支出和占用之和以下，或操作不属于该团队的项目时，HTTP 返回对应错误。

## Answer

实现提交：`8768923`（team-budget-03: 实现项目上限配置与查询）。

前置：`team-budget/01`、`team-budget/02` 原先只在 `team-budget-01` 分支，main 上不存在；经确认先集成，main 合并提交 `f15dff8`（解决 `ErrorCode.java` 双方新增码的冲突），合并后 `mvn clean verify` 85 项通过，本票以该提交为基线。

### 入口与规则

- 正式入口：`GET/PUT /api/v1/teams/{teamId}/projects/{projectId}/budget`，由 `TeamBudgetController` 委派 `ProjectBudgetService`（`readProjectBudget` / `configureLimit`）。GET 与 PUT 返回同一视图：`projectLimit`、`confirmedExpense`、`occupiedBudget`、`remainingLimit`（项目剩余额度 = 上限 − 已确认支出 − 已占用预算）。
- 权限：复用 01 票的 `TeamBudgetAccessGuard`，新增 `requireProjectBudgetAccess`，内部仍走 `requireOwnerScope`。未登录 `401 AUTH_REQUIRED`；所属团队的有效成员但不是负责人 `403 FORBIDDEN`；不在团队查看范围 `404 TEAM_NOT_FOUND`。管理员标记不参与判定，与其他预算入口一致。
- 校验顺序固定为「团队范围 → 项目归属 → 金额 → 下限」。项目归属先于金额，保证对不属于本团队的项目不返回金额校验结果；读取路径同序。
- 项目归属：`ProjectRepository.findByIdAndTeamId`，只认路径团队名下的项目。属于其他团队的项目、以及 V5 之前没有团队归属的历史项目，统一 `404 PROJECT_NOT_FOUND`，与「编号不存在」不区分，避免探测他人项目。
- 项目上限与团队总预算相互独立：配置只写 `project_budget`，不读写 `team_budget`，因此两个项目上限合计高于团队总预算时两次配置均成功，团队可用预算保持原值（ADR 0015）。项目上限合计不设上限。
- 下限：新上限低于该项目 `confirmed_expense + occupied_budget` 时 `409 BUDGET_LIMIT_TOO_LOW`，事务整体回滚，原上限与原剩余额度保留；恰等于下限允许，剩余额度归零。比较对象是库内已用额度，不是请求体。
- 金额精度：抽取 `common/BudgetAmountRules.requireAmount`，团队总预算与项目上限共用同一实现（02 票的私有 `requireAmount` 改为委派，消息仍为「团队总预算…」）。负数、缺失、超过两位小数统一 `422 INVALID_AMOUNT`，`setScale(2, UNNECESSARY)` 不四舍五入。
- 币种：项目预算表按规格第 3 节只存上限与两项已用额度，不存币种，金额与团队共用团队已固定币种，故无改写入口、也不会出现 `CURRENCY_MISMATCH`。规格第 2 节允许「尚未配置或已配置预算」时配置项目上限，因此团队预算尚未配置时也可先设项目上限（此时没有金额进入团队结算，不存在币种冲突）。
- 新增错误码：`PROJECT_NOT_FOUND`（404，符号码）。`BUDGET_NOT_FOUND`（项目预算尚未配置）、`BUDGET_LIMIT_TOO_LOW`、`INVALID_AMOUNT` 复用 02 票已定义的码。
- 迁移：新增 `V9__create_project_budget.sql`，`project_budget` 以 `(team_id, project_id)` 唯一，金额列 `DECIMAL(14, 2)`，外键指向 `team(id)` 与 `project(id)`；V1–V8 未改动。

### 未采纳与遗留

- 未拆成 `ProjectBudgetQueryService` / `ProjectBudgetConfigurationService`：两者共用同一门禁、同一项目归属查询与同一视图，拆分会产生两处重复的归属校验，故保留单一服务并在类注释说明。
- 未把 `requireNotBelowUsed` 与 `TeamBudgetAccessGuard` 的三个门禁方法参数化合并：两处比较对象（`TeamBudget` / `ProjectBudget`）与失败消息不同，合并会引入与领域无关的消息参数。
- 未合并测试类的 `register` / `login` / HTTP 骨架：仓库既有 4 个测试类各自保留，02 票同样未采纳该建议。
- 并发首次配置未做唯一键特判（两个请求同时首配会撞 `uk_project_budget_team_project`），并发审批与占用归 05 票。
- `save` 为整行更新：后续票若并发改写 `confirmed_expense` / `occupied_budget`，需改为定向更新或加锁，登记给 05 票。

## TDD 证据

1. 首轮红灯（结构）：先写 `ProjectBudgetLimitTest`（5 个用例）再运行 `mvn -B test -Dtest=ProjectBudgetLimitTest`，`Tests run: 5, Errors: 5`，夹具清理即失败：H2 `Table "PROJECT_BUDGET" not found`，证明表结构与入口都还不存在。
2. 次轮红灯（行为）：补 `V9` 迁移、`ProjectBudget`、`ProjectBudgetRepository`、`ProjectRepository.findByIdAndTeamId` 与 `PROJECT_NOT_FOUND` 后，Flyway 日志 `Successfully applied 9 migrations ... now at version v9`，`Tests run: 5, Failures: 5`。失败点为：首次配置与回查期望 200 实得 404、低于下限期望 409 实得 404、未配置回查期望 `BUDGET_NOT_FOUND` 实得空码、成员期望 403 实得 404、非法金额期望 422 实得 404，根因是两条路径都还没有处理器。
3. 绿灯：补 `ProjectBudgetService`、`ProjectBudgetView`、`ProjectBudgetUpdateRequest`、`TeamBudgetAccessGuard.requireProjectBudgetAccess` 与控制器两个映射后，`ProjectBudgetLimitTest` 5/5 通过。
4. 全量：`mvn -B clean verify` 90 个测试通过、0 失败、0 错误、BUILD SUCCESS（基线 85 + 本票 5）。
5. code-review 双轴后修复两处并补一条断言：① `configureLimit` 的金额校验移到项目归属之后，读路径与写路径顺序一致，且他人项目带非法金额也返回 404；② `PROJECT_NOT_FOUND` 注释补「规格第 4 节」引注；③ 归属用例新增「他人项目 + 负数金额 → 404 PROJECT_NOT_FOUND」。
6. 修复后复跑：`mvn -B clean verify` 90/90、BUILD SUCCESS；实现提交 `8768923` 仅含本票 13 个明确路径。
