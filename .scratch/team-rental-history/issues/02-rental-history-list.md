# 02 查询未登记费用、已取消和已拒绝的记录列表

Type: task
Status: resolved
Blocked by: foundation/06, team-rental-history/01, compute-applications/03, compute-applications/08

## 目标

按既定过滤和分页方式列出团队租借记录，并明确区分内部申请与实际费用。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

团队租借记录列表、呈现、去重和分页、验收。

## 验收标准

- [x] 一次列表 HTTP 查询可显示已拒绝及已取消的原申请状态，未登记费用的记录标为尚无费用登记。
- [x] 同一算力申请只占列表一条，按规格支持状态、项目、申请人与分页条件。

## Answer

- 基线 `c26a92703cb4fe09551fa22e7ac88688ed35381f` 已集成 9-1，基线全量验证通过 397 项。本票列出的前置票均为 `resolved`。
- 实现提交 `db1940d9a8346c399cc5945d12168153a64017d3`。
- 正式入口为 `GET /api/v1/teams/{teamId}/rental-history`。支持 `status`、`projectId`、`applicantAccountId`、`page`、`pageSize`，返回 `items`、`page`、`pageSize`、`totalItems`、`totalPages`。
- 列表和总数使用相同的路径团队与申请筛选条件。有效普通成员只能查原申请人为本人的记录，所属团队负责人可查团队内全部记录。申请状态取自原单。页面按申请记录时间、申请编号分别降序，只批量补充本页申请的费用登记状态。
- 沿用现有启动方式和数据库结构，无需新增迁移或配置。费用明细、费用更正、完整详情和模拟业务数据标记由后续票验收。

### 验收证据

`RentalHistoryListTest` 使用真实内嵌 Tomcat、H2 和 Flyway，调用正式 HTTP 接口。账号、会话、成员添加与移除走正式接口，申请、方案和费用使用数据库夹具。

| 场景 | 验收结果 |
| --- | --- |
| 已拒绝、已取消、已批准，且未登记费用 | 一次请求返回 `REJECTED`、`CANCELLED`、`APPROVED` 原状态与 `expenseStatusLabel`「尚无费用登记」。官方租赁入口返回 302 后，批准申请仍显示该标记 |
| 已有费用登记 | 一笔申请关联多项费用明细与凭证仍只占一条。申请状态参与筛选，另返回费用登记的 `PENDING_REVISION` |
| 本人、负责人及团队路径 | 成员只见本人，负责人可见所属团队多人的记录。同一申请人在两个团队的记录按路径隔离。成员筛选他人或负责人请求其他团队返回 `404 TEAM_NOT_FOUND` |
| 移除后沿用原会话、未登录 | 移除后成员查原团队返回 `404 TEAM_NOT_FOUND`，原团队负责人仍能查询其历史。未登录返回 `401 AUTH_REQUIRED` |
| 状态、项目、申请人组合筛选与分页 | 组合筛出 3 项，每页 2 项。跨页按记录时间和编号降序，超出末页时为空，三页的总数均为 3 |
| 分页和输入限制 | 默认第 1 页、20 条，接受单页 100 条；超限、非法页码、编号或状态返回 `400 INVALID_INPUT` |

## TDD 证据

1. `mvn -B -Dtest=RentalHistoryListTest test` 第一轮先红。正式列表 HTTP 返回 404，期望 200。接入列表与费用登记状态后通过 1 项。
2. 同一命令第二轮先红。组合筛选、成员筛选他人和分页大小各有一个断言失败。接入请求筛选和分页后通过 4 项。
3. `mvn -B clean verify` 通过 401 项，0 失败、0 错误、0 跳过。H2 验收库通过 Flyway 迁移至 V25。
4. 双轴 `code-review` 的规格轴未发现缺项，规范轴无硬性违规。规范轴指出 `404 TEAM_NOT_FOUND` 文案重复。列表入口负责校验请求的申请人筛选条件，沿用 9-1 的权限方法和相同的 404 响应。团队编号非法时先返回 `400 INVALID_INPUT`，与现有团队列表的路径校验顺序一致。
5. 审查后运行 `mvn -B -Dtest=RentalHistoryListTest,RentalHistoryAccessTest,ApplicationAccessTest,DirectMemberRemovalTest,OfferEntryStatusTest test`，通过 32 项，0 失败、0 错误、0 跳过。
