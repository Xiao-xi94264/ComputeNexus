# 05 传播模拟业务数据标记并保留真实报价来源

Type: task
Status: resolved
Blocked by: foundation/06, team-rental-history/03

## 目标

让演示团队的费用与租借回查明确标示模拟业务数据。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

费用与团队租借记录的演示标识及来源展示、验收。

## 验收标准

- [x] 查询演示团队的费用登记和租借记录时，响应包含模拟业务数据标记。
- [x] 在同一条记录中可继续回查所引用真实公开报价的来源与核验时间。

## Answer

实现提交：`df89a57`（`team-rental-history-05: 传播模拟业务数据标记并保留真实报价来源`）。

- 标记来源：所属团队的 `team.simulated_business_data`，与费用登记详情经团队关联取到的标记同源（ADR 0026）；列表一次请求只读一次团队标记，不随后续方案或报价更新变化。
- 传播范围：`GET /api/v1/teams/{编号}/rental-history` 每条记录的顶层 `simulatedBusinessData`；`GET /api/v1/teams/{编号}/rental-history/{申请编号}` 的顶层 `simulatedBusinessData`。费用登记详情 `GET /api/v1/applications/{编号}/expense` 的既有标记核对后未改动。
- 未改动：`snapshot.sourceUrl` 与 `snapshot.verifiedAt` 仍取提交时保存的快照（ADR 0018）；权限、分页、状态、费用结算字段与负责人预算流水口径不变；费用更正子对象归 9-4，本票不涉及。
- 复核方式：`mvn -B clean verify` 通过（410 个测试，0 失败）；验收用例 `DemoRecordLabelTest` 以正式 HTTP 对照演示团队与普通团队的三处读取。

部署步骤：无新增迁移、配置或环境变量，按既有方式启动（`mvn spring-boot:run`，或打包后运行 jar）；演示数据仍由 `--spring.profiles.active=demo` 配合 `DEMO_SEED_PASSWORD` 触发。

## TDD 证据

- 红灯（列表）：`RentalHistoryListTest#marksEveryListItemOfSimulatedTeamAndLeavesNormalTeamUnmarked` 首次运行在标记断言处失败（`Expecting value to be true but was false`），说明列表未带标记；同轮先修正了一处测试自身的排序假设（同一记录时间按编号降序）。
- 绿灯（列表）：新增 `TeamRepository#findSimulatedBusinessDataById`、`RentalHistoryListItem.simulatedBusinessData` 并在查询服务组装时传入后，该类 5 例通过。
- 红灯（详情）：`RentalHistoryDetailTest#marksSimulatedTeamRecordWhileKeepingSavedQuoteSourceAndVerificationTime` 在同一标记断言处失败。
- 绿灯（详情）：`RentalHistoryDetail.simulatedBusinessData` 接入后，该类 6 例通过，快照来源与核验时间断言保持通过。
- 验收对照：`DemoRecordLabelTest` 2 例，覆盖演示团队费用详情、租借列表与记录详情标记一致，普通团队三处均不标记，同一记录仍返回已保存的 `sourceUrl` 与 `verifiedAt`，以及状态、分页、负责人预算流水与普通成员不可见等原有口径。
- 复测：`mvn -B clean verify`，410 例 0 失败，BUILD SUCCESS。
