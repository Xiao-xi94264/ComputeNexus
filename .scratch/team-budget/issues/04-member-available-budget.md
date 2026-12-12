# 04 向已添加成员展示实时可用预算

Type: task
Status: resolved
Blocked by: foundation/06, team-budget/02, team-membership/02

## 目标

为新增团队成员提供所属团队的可用预算视图。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

普通成员预算视图、读取模型、验收。

## 验收标准

- [x] 已直接添加的普通成员查询所属团队预算，响应返回币种和可用预算，不包含负责人可见的预算明细和流水。
- [x] 查询的可用预算等于团队总预算减去已占用预算与已确认支出。

## Answer

实现提交：`9aa09f6`（team-budget-04: 补充成员可用预算跨模块验收）。

### 基线说明

开工时本票 `Blocked by` 的 `team-budget/02` 与 `team-membership/02` 未进入 main
（main 停在 `3db9b08`；两项实现分别只存在于分支 `team-budget-01` 的 `68bd7ce`
与 `team-membership-01` 的 `5a2ec87`）。经确认后，在本票工作树 `team-budget-04`
内先合入这两支，main 未改动：

| 合并提交 | 内容 | 冲突处理 |
| --- | --- | --- |
| `e365b98` | team-budget-01/02：预算读取门禁、总预算配置与固定币种、`V8__create_team_budget.sql` | `common/ErrorCode.java`，两侧条目全量保留 |
| `6deda84` | team-membership-01/02：成员管理门禁、按唯一用户名直接添加 | `common/ErrorCode.java`，同上 |

合并后前置基线 `mvn -B clean verify` 为 102/102 通过。

### 实现结论

既有实现已满足两条验收，本票不新增生产代码，只补跨模块集成测试
`src/test/java/com/computenexus/budget/MemberAvailableBudgetTest.java`：

- 读取入口 `GET /api/v1/teams/{teamId}/budget` → `TeamBudgetController` →
  `TeamBudgetQueryService`，先过 `TeamBudgetAccessGuard.requireReadAccess`：负责人优先，
  其后为状态 ACTIVE 的有效成员，两者都不满足统一 404 `TEAM_NOT_FOUND`。
- 视图按身份裁剪：负责人得 `TeamBudgetOwnerView`（币种、团队总预算、已确认支出、
  已占用预算、可用预算），有效成员得 `TeamBudgetMemberView`（仅币种与可用预算）。
- 可用预算由 `TeamBudget.availableBudget()` 计算：团队总预算 − 已确认支出 − 已占用预算。
- 直接添加入口 `POST /api/v1/teams/{teamId}/members` 写入一条 ACTIVE 团队关系；
  会话只保存账号编号，权限每次按库内状态判定，因此同一会话在加入后立即取得读取范围。

### 可观察证据

| 步骤 | 请求或操作 | 观察结果 |
| --- | --- | --- |
| 1 | 普通账号登录（加入前） | 取得容器签发的 `JSESSIONID` |
| 2 | 同一会话 `GET /api/v1/teams/{id}/budget` | 404 `TEAM_NOT_FOUND`；`team_membership` 无 ACTIVE 行（COUNT=0） |
| 3 | 负责人 `POST /api/v1/teams/{id}/members`，体 `{"username":"…"}` | 201，`code=0`，`data.status=ACTIVE`，`teamId`/`accountId` 与目标一致；库内 ACTIVE 行 COUNT=1 |
| 4 | 同一普通会话 `GET /api/v1/teams/{id}/budget` | 200，`data` 字段集合恰为 `{currency, availableBudget}`，`availableBudget=500.00` |
| 5 | 库内 `total_budget - confirmed_expense - occupied_budget` | `1000.00 − 200.00 − 300.00 = 500.00`，与响应一致 |
| 6 | 负责人 `PUT /api/v1/teams/{id}/budget` 提额至 1200.00 后，同一成员会话再读 | 200，`availableBudget=800.00`，字段集合仍为两项 |
| 7 | 负责人本人 `GET /api/v1/teams/{id}/budget` | 200，五字段（含总预算、已确认支出、已占用预算），证明裁剪只发生在成员视图 |

数据准备：团队总预算经正式 PUT 写入（首次配置带币种 CNY）；已确认支出 200.00 与
已占用预算 300.00 按迁移后的 `team_budget` 表结构直接准备——写入这两项的审批与结算
入口分属算力申请与费用登记规格，不在本票范围。团队本身用既有 `TeamService` 初始化
（地基 04 票无 HTTP 入口）。

### 未采纳与遗留

- 成员读取完整流水被拒（规格场景 4 后半段）与成员遇未配置预算返回 404 `BUDGET_NOT_FOUND`
  已由 01 票覆盖（前者经 `BudgetGateTestController` 探针验证门禁），本票不重复；流水正式
  入口属 06 票。
- 无部署步骤变更：不新增迁移、不新增配置项。

## TDD 证据

1. 首轮（新增测试对既有实现）：`mvn -B test -Dtest=MemberAvailableBudgetTest`
   → `Tests run: 2, Failures: 0, Errors: 0`。票面允许"现有实现若满足验收，只补集成测试
   和票的记录"，因此首轮即绿灯，生产代码未改。
2. 变异一（`TeamBudgetQueryService` 对成员也返回完整视图，模拟漏裁剪）：
   `Tests run: 2, Failures: 2`，`expected ["availableBudget", "currency"]`
   而 `but was ["currency", "totalBudget", …]` —— 字段集合断言对"只含币种与可用预算"
   具有判别力。
3. 变异二（`TeamBudget.availableBudget()` 漏减已占用预算）：
   `Tests run: 2, Failures: 2`，`expected 500.00 but was 800.0`、
   `expected 600.00 but was 750.0` —— 口径断言对"总预算减两项"具有判别力。
4. 撤掉两处变异后 `git status --short -- src/main` 为空，单测 2/2 恢复通过。
5. 全量：`mvn -B clean verify` → `Tests run: 104, Failures: 0, Errors: 0, Skipped: 0`，
   BUILD SUCCESS（前置基线 102 + 本票 2）。
6. code-review 双轴审查：成文标准无硬性违规；采纳修复——抽取
   `availableBudgetInDatabase` 消除重复算术、删除无调用者的 `currency == null` 与
   `sessionId == null` 分支、`activeMemberships` 更名 `activeMembershipCount`、
   `assertError` 去掉无人使用的返回值、精简成员字段负向断言、移除未使用局部变量并校正
   类注释中"全部走 HTTP"的表述。修复后单测 2/2 与全量 104/104 复测通过。
7. 提交隔离：实现提交 `9aa09f6` 仅含一个测试路径；票记录单独提交。
