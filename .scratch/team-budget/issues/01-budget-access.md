# 01 校验团队预算的读取和维护权限

Type: task
Status: resolved
Blocked by: foundation/06

## 目标

为预算读写入口核对身份与所属团队范围。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

预算访问校验、查询及维护入口、验收。

## 验收标准

- [x] 普通成员可以请求所属团队可用预算；同一账号调用配置或完整流水入口时被拒绝。
- [x] 负责人的允许范围限于所属团队，跨团队请求无法读取或修改对应预算。

## Answer

实现提交：`d12e3bf`（team-budget-01: 实现团队预算读取与维护门禁）。

### 门禁与读取入口

- 可复用门禁：`TeamBudgetAccessGuard.requireReadAccess/requireMaintenanceAccess/requireLedgerAccess`。读取范围只认两种身份：`team.owner_account_id` 指向的所属团队负责人，或 `team_membership.status = 'ACTIVE'` 的有效成员；负责人优先于成员。两者都不满足时统一返回 `404 TEAM_NOT_FOUND`，不区分「团队不存在」与「无查看范围」。维护额度与读取完整流水在可见范围内再要求负责人，成员返回 `403 FORBIDDEN`。平台管理员标记不参与任何判定，管理员未以成员/负责人身份加入团队时同样 404。
- 读取入口：`GET /api/v1/teams/{teamId}/budget`。未登录 `401 AUTH_REQUIRED`；普通成员只返回 `currency`、`availableBudget` 两个字段；负责人返回 `currency`、`totalBudget`、`confirmedExpense`、`occupiedBudget`、`availableBudget` 五个字段。可用预算按规格第 3 节在读取时计算，不落冗余列。
- 错误码：本功能按规格第 4 节使用 `AUTH_REQUIRED` / `FORBIDDEN` / `TEAM_NOT_FOUND` / `BUDGET_NOT_FOUND` / `INVALID_AMOUNT`；`foundation-05` 的 `owner-check` 与 `/auth/me` 继续返回数字码 `401` / `403`，未改动既有契约。
- 复用：身份取 `CurrentAccountService.requireCurrentAccount`，团队身份判定取 `PermissionService.isTeamOwner/isActiveMember`，响应统一包 `Result`，表访问放在 `mapper` 层，未引入新依赖或新分层。

### 测试专用 HTTP 入口与实际接入范围

预算配置（02 票）与预算流水查询（06 票）尚无正式处理器，本票在测试源集内提供 `BudgetGateTestController`，只在 `TeamBudgetAccessTest` 的上下文中注册，不进入生产包：

- `PUT /api/v1/teams/{teamId}/budget`：调用 `requireMaintenanceAccess`，通过后只改 `team_budget.total_budget` 一个字段。未实现额度下限、币种一致性、金额精度等 02 票规则；仅对空值/负数返回 `422 INVALID_AMOUNT`，避免探针自身 500。
- `GET /api/v1/teams/{teamId}/budget-transactions`：调用 `requireLedgerAccess`，通过后返回空页。未实现页码/分页大小校验与流水查询，属 06 票。

正式处理器落地时应删除该测试控制器，并把测试改打正式路径；本票验收的是同一套 `TeamBudgetAccessGuard` 的实际拒绝/放行结果。

### 存储与迁移

- 新增 `V8__create_team_budget.sql`，只建 `team_budget`：`team_id` 唯一并外键指向 `team`，含 `currency`、`total_budget`、`confirmed_expense`、`occupied_budget`，金额 `DECIMAL(14, 2)`。未建项目预算、预算流水，也未实现审批占用、释放、结算或流水写入。
- V7 预留给团队成员票，合并顺序为 V7 先于 V8；全新库按 V1–V6、V8 应用，Flyway 允许该版本空档。若持久化库已先应用 V8，再补 V7 需开启 `outOfOrder` 或重建库，故合并时先合并 V7。
- 术语「币种」已在原仓库当前 `GLOSSARY.md` 中定义；该文件另有并行票的未提交改动，本票未改动它，避免覆盖他人工作。

### 审查结论

- 已修复：负责人视图去掉规格未要求的 `teamId` 字段；`TeamBudgetQueryService.read` 更名 `readBudget`；维护/流水门禁收敛到同一个 `requireOwnerScope`；本票错误码改为规格第 4 节的符号码；测试中为消除变量而写的无效断言已删除。
- 未采纳：不为 V8 与 404 合并策略补 ADR——两者分别由票面「预留 V8」与规格第 4 节直接指定，且 V2–V5 的同类结构迁移无 ADR 先例；不新增全局异常处理器，`failure()` 的重复沿用 `foundation-05` 的待办；测试清理沿用 `PermissionCheckTest` 的全表清理方式，保证共享 H2 下的隔离。

## TDD 证据

1. 首轮红灯（编译）：先写 `TeamBudgetAccessTest` 与测试专用探针，运行 `mvn -B test -Dtest=TeamBudgetAccessTest`，编译失败 9 处：`TeamBudget`、`TeamBudgetRepository`、`TeamBudgetAccessGuard`、`ErrorCode.BUDGET_NOT_FOUND` 找不到符号。
2. 次轮红灯（行为）：补 V8、领域与仓储、恒放行的门禁骨架、恒返回空数据的读取入口后，Flyway 日志 `Successfully applied 7 migrations ... now at version v8`，`Tests run: 6, Failures: 6`。失败点为：未登录读预算期望 401 实得 200；成员响应字段数期望 2 实得 0；负责人完整预算取不到数据；管理员、失效成员、未配置预算的团队均期望 404 实得 200。
3. 绿灯：补上会话身份读取、负责人/有效成员范围判定、成员与负责人视图裁剪、`BUDGET_NOT_FOUND` 后，`TeamBudgetAccessTest` 6/6 通过。
4. code-review 双轴审查后修复五处：① 预算入口错误码改为 `AUTH_REQUIRED` / `FORBIDDEN`，与规格第 4 节一致，测试同步断言；② 负责人视图删除多余的 `teamId`；③ 维护与流水门禁合并为参数化的 `requireOwnerScope`；④ `read` 更名 `readBudget`；⑤ 删除测试中为消解变量而写的 `assertThat(outsiderId).isNotNull()`。测试探针补空值/负数金额的 `422 INVALID_AMOUNT`，避免 500；额度下限、币种与分页规则仍留给 02/06。
5. 修复后复跑：`TeamBudgetAccessTest` 6/6 通过；全量 `mvn clean verify` 54 测试通过、0 失败、0 错误（原 48：注册 4、登录 4、探活 4、公共组件 5、算力方案 7、权限 7、种子 10、账号服务 1、团队初始化 6；新增 6）。
6. 审查未采纳的建议与理由见 Answer「审查结论」；V7/V8 合并顺序与持久库的 `outOfOrder` 风险已写入迁移注释和 Answer。
