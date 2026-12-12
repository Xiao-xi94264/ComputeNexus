# 02 配置团队总预算和固定币种

Type: task
Status: resolved
Blocked by: foundation/06, team-budget/01

## 目标

负责人建立与维护所属团队的总额度。首次配置写入币种。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

团队预算配置及查询、验收。

## 验收标准

- [x] 负责人首次配置时返回已生效的团队总预算和币种，后续查询可回查。
- [x] 修改到低于已确认支出与已占用预算之和的额度被拒绝，已设币种不能改写。

## Answer

实现提交：`68bd7ce`（team-budget-02: 实现团队总预算配置与固定币种）。

### 入口与规则

- 正式入口：`PUT /api/v1/teams/{teamId}/budget`，由 `TeamBudgetController.configureBudget` 委派
  `TeamBudgetConfigurationService.configureBudget`，校验与写入在同一事务内完成，任一步失败保留原值。
- 权限：先过 01 票的 `TeamBudgetAccessGuard.requireMaintenanceAccess`。未登录 `401 AUTH_REQUIRED`；
  成员或跨团队账号在可见范围内但非负责人 `403 FORBIDDEN`，不在可见范围 `404 TEAM_NOT_FOUND`。
  门禁先于金额校验，因此成员即使提交非法金额也是 403。
- 首次配置：`team_budget` 无记录时必须有币种，写入 `currency`、`total_budget`，已确认支出与已占用预算置 0。
  成功后返回负责人完整视图（`currency`、`totalBudget`、`confirmedExpense`、`occupiedBudget`、`availableBudget`），
  与 `GET /api/v1/teams/{teamId}/budget` 的负责人视图字段一致，可直接回查。
- 后续配置：币种留空即沿用原币种；填入不同币种 `409 CURRENCY_MISMATCH`。新额度低于库内
  `confirmed_expense + occupied_budget` 时 `409 BUDGET_LIMIT_TOO_LOW`，恰等于下限允许，可用预算归零。
  「先查后改」在持锁事务内读取，写入前重新比较，比较对象是库内已用额度而不是请求体。
- 金额精度：按规格第 5 节保留两位小数，`setScale(2, UNNECESSARY)` 不四舍五入；负数、缺失、超过两位小数
  统一 `422 INVALID_AMOUNT`。容量上限按规格标注交由运行环境验证，本票不额外设限。
- 币种：按三位字母货币代码处理，落库前统一大写；首次配置缺失或格式不可用返回 `400 INVALID_INPUT`。
  规格第 4 节未枚举该失败（它只列业务冲突），按复核清单「输入错误用 400」与 `INVALID_INPUT` 既有先例处理，
  未新造语义相同的错误码。
- 新增错误码：`BUDGET_LIMIT_TOO_LOW`、`CURRENCY_MISMATCH`（均为 409，符号码，口径同规格第 4 节）。
  `ErrorCode` 中既有共用码与 `foundation-05` 数字码契约未改动，其他分支加入的共享码保持原样。

### 测试迁移

- 删除 `BudgetGateTestController` 的 PUT 探针，只保留 `GET /budget-transactions` 的流水门禁探针；
  测试上下文启动成功即证明同一路径只剩一处 PUT 映射。
- `TeamBudgetAccessTest`（01 票）改打正式入口，维护门禁断言不变，6/6 通过；流水门禁断言全部保留。
- 新增 `TeamBudgetConfigurationTest`：首次配置与回查、首配缺币种、低于下限与恰好等于下限、改写币种与重复提交原币种、
  成员/跨团队/未登录拒绝且数据不变、负数/缺失/三位小数。

### 未采纳与遗留

- 未修改 `GLOSSARY.md`：`币种` 尚无词条，但票面文件范围不含该文件，且 01 票已因并行分支冲突选择不动它，留待词汇表维护方统一补入。
- 未特判首次配置的并发唯一键冲突（两个负责人请求同时首配会撞 `uk_team_budget_team`）。本票范围只到配置，
  并发占用与审批归 05 票，故只记录不实现。
- 项目上限、审批占用、并发审批、流水查询与结算不在本票范围，分别属 03–06 票。

## TDD 证据

1. 首轮红灯（行为）：先写 `TeamBudgetConfigurationTest`，运行
   `mvn -B test -Dtest=TeamBudgetConfigurationTest`，`Tests run: 6, Failures: 6`。失败点：首次配置期望 200 实得 400；
   低于下限期望 409 实得 200；改写币种期望 409 实得 400；首配缺币种期望 400 实得 404；成员期望 403 实得 400；
   三位小数期望 422 实得 200。根因是 PUT 仍由 01 票测试探针的 `Map` 入参处理器承载，缺少额度下限、币种与校验顺序。
2. 最小实现：补正式 PUT 入口、`TeamBudgetConfigurationService`、`TeamBudgetUpdateRequest`、两个 409 错误码与实体首次配置构造器，
   删除探针 PUT 后，`TeamBudgetConfigurationTest` 与 `TeamBudgetAccessTest` 合计 12/12 通过。
3. 全量：`mvn -B clean verify` 60 个测试通过、0 失败、0 错误、BUILD SUCCESS（原 54 + 本票 6）。
4. code-review 双轴后修复四处：① 读取与配置重复拼装负责人视图，收敛为 `TeamBudgetOwnerView.of(TeamBudget)`；
   ② 币种格式错误复用「必须提供」消息，拆出 `CURRENCY_INVALID_MESSAGE`；③ 实体构造器重复声明两位精度，交回 `DECIMAL(14, 2)` 列定义；
   ④ 删除规格未要求的 12 位整数容量上限校验。未采纳：测试类各自保留 HTTP 骨架（仓库既有 4 个测试类同做法）、
   `400 INVALID_INPUT` 口径（见 Answer）、首配并发唯一键特判（属 05 票）。
5. 修复后复跑：`mvn -B clean verify` 60/60、BUILD SUCCESS；实现提交 `68bd7ce` 仅含本票 10 个代码路径。
