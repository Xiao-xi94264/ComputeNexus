# 01 校验申请本人和所属团队的范围

Type: task
Status: resolved
Blocked by: foundation/06, team-membership/02

## 目标

保护算力申请的查询及动作入口，区分本人和所属团队负责人权限。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

算力申请访问校验、列表与详情、验收。

## 验收标准

- [x] 用同一团队的两名普通成员查询时，两人各自只能看到本人申请，负责人可查看所属团队申请。
- [x] 普通成员调用审批，或其他团队身份查询该申请时，HTTP 返回对应的拒绝或不可见结果。

## Answer

实现提交：`f23b205`（`compute-applications-01: 实现申请本人与所属团队访问范围`）。

### 基线说明

- 本票工作树基于当时已集成的 main `3db9b08`。会话期间 main 前移到 `f15dff8`（集成 team-budget-01/02），
  迁移编号因此取 `V9`，避开 main 已占用的 `V8__create_team_budget.sql`，合并时按版本顺序生效。
- `Blocked by` 的 team-membership/02「直接添加成员」不在该基线：实现提交 `3320953`、`5a2ec87` 只在
  `team-membership-01` 分支，merge-base 为 `5309382`，并缺 main 已有的 compute-offers-02 与 compute-recommendations-01。
  经确认，本票以数据库准备成员关系完成验收，未新增添加成员入口；业务结果不受影响，该分支集成后可直接以其 HTTP 入口复验。

### 新增接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| GET | `/api/v1/teams/{teamId}/applications` | 所属团队负责人看全部申请；有效成员只看本人申请；支持 `projectId`、`status`、`page`、`pageSize`，按记录时间倒序、同时间按编号倒序 |
| GET | `/api/v1/applications/{applicationId}` | 申请人本人（仍为有效成员）与所属团队负责人可见，其余身份按不可见处理 |

错误契约：未登录 `401 AUTH_REQUIRED`；无所属团队身份、可见但非负责人审批 `403 FORBIDDEN`；
团队不存在 `404 TEAM_NOT_FOUND`；申请不存在或超出查看范围 `404 APPLICATION_NOT_FOUND`；非法编号、分页或筛选 `400 INVALID_INPUT`。

### 可复用审批门禁

`ApplicationApprovalAccessService.requireApprover(applicationId, accountId)`：先按 `ApplicationViewScope`
判定可见性（申请不存在与不可见返回同一 404），再要求调用者是所属团队负责人（可见但非负责人返回 403），
通过时返回申请供审批入口继续使用。05/03 等票的 decisions 入口可直接复用，无需重复判定负责人身份。

查看范围规则集中在 `ApplicationViewScope`：负责人按 `team.owner_account_id`；成员只认本人申请且
成员关系仍为 `ACTIVE`（离队本人失去查看权限，申请由负责人保留查阅，依据 ADR 0005 与团队成员规格第 2 节）。

### 数据

`V9__create_compute_application.sql` 建立 `compute_application`：团队、项目、申请人、经办人、算力租赁方案、
申请金额、批准金额、币种、租用时长、状态、记录时间；状态取值按规格第 2 节列全（待审批、待修改、已批准、
已拒绝、已取消、待费用确认、已结算）。方案和报价快照、申请变更与审批记录分表留给 02、04 票，本票不建。

### 验收证据

1. 同队两名普通成员与所属团队负责人（`ApplicationAccessTest#teamOwnerSeesOwnTeamApplicationsWhileEachMemberSeesOnlyOwn`）
   - 负责人 `GET /api/v1/teams/{A}/applications` → 200，返回该团队两笔申请（成员 A2 的已批准、成员 A1 的待审批），
     `totalItems=2`，不含团队 B 的申请；列表项含团队、项目名称、申请人用户名、状态、申请金额与币种。
   - 成员 A1 → 200，仅本人 1 笔（`totalItems=1`）；成员 A2 → 200，仅本人 1 笔。
   - 团队 B 负责人查询团队 B → 仅团队 B 那 1 笔。
   - 读取后数据库 `compute_application` 状态与批准金额保持写入值。
2. 普通成员审批与其他团队读取（`#approvalPermissionGuardAllowsOnlyOwnTeamOwner`、`#detailIsVisibleOnlyToApplicantAndOwnTeamOwner`、`#listRejectsCallersOutsideTeamScopeAndReportsMissingTeamAndInvalidInput`）
   - 成员 A1 对本人申请调用 `requireApprover` → `APPLICATION_FORBIDDEN`（对应 HTTP 403 FORBIDDEN）；团队 A 负责人通过并取回该申请。
   - 同队成员 A2、管理员（本团队仅为普通成员）、团队 B 负责人、无团队身份账号读团队 A 申请详情 → 404 `APPLICATION_NOT_FOUND`，
     与未知编号响应完全一致。
   - 团队 B 身份读团队 A 申请详情 → 404 `APPLICATION_NOT_FOUND`；查询团队 A 列表 → 403 `FORBIDDEN`。
   - 未登录 → 401 `AUTH_REQUIRED`；不存在的团队 → 404 `TEAM_NOT_FOUND`；非法分页、项目或状态 → 400 `INVALID_INPUT`。
3. 管理员按实际团队身份取权限（`#administratorTakesPermissionsFromActualTeamIdentity`）
   - 管理员作为团队 A 普通成员 → 仅本人 1 笔；对没有身份的团队 B → 403 `FORBIDDEN`；
     成为团队 C 负责人后 → 团队 C 全部申请。
4. 筛选与分页（`#listAppliesProjectAndStatusFiltersWithStablePaging`）
   - `projectId`、`status` 及组合筛选生效；其他团队的项目编号只筛出空页，不泄露项目归属。
   - `pageSize=2` 第 1 页 2 条、第 2 页 1 条、第 3 页空，`totalItems=3`、`totalPages=2`；成员分页只统计本人 2 笔。

## TDD 证据

1. 列表可见范围：新增 `teamOwnerSeesOwnTeamApplicationsWhileEachMemberSeesOnlyOwn` → 红（`compute_application`
   表不存在，清理语句报 `BadSqlGrammar`）→ 建立 V9 迁移、实体、状态枚举、仓储、服务与控制器 → 绿（1 条）。
2. 鉴权与错误契约：新增 `listRejectsCallersOutsideTeamScopeAndReportsMissingTeamAndInvalidInput` → 首次运行即绿
   （401/403/404/400 分支随列表实现一并落地），保留为回归断言。
3. 详情可见范围：新增 `detailIsVisibleOnlyToApplicantAndOwnTeamOwner`、`applicantWhoLeftTheTeamCanNoLongerReadOwnApplication`
   → 红（无 `/api/v1/applications/{id}` 路由，期望 200 实得 404）→ 实现 `ApplicationDetail`、服务方法与路由 → 绿。
4. 审批门禁：新增 `approvalPermissionGuardAllowsOnlyOwnTeamOwner` → 红（编译失败：`ApplicationApprovalAccessService` 不存在；
   补类后再次红于 `assertThatThrownBy` 未导入）→ 实现门禁 → 绿。
5. 筛选、分页与管理员身份：新增 `listAppliesProjectAndStatusFiltersWithStablePaging`、`administratorTakesPermissionsFromActualTeamIdentity`
   → 红（测试自身把团队编号拼进查询串，请求报 `port out of range`）→ 修正测试路径后绿；生产侧筛选与分页已由第 1 步实现，此处为回归覆盖。
6. code-review 修复后复测：
   - DTO 改用状态枚举并加 `@JsonInclude(NON_NULL)`，与 `OfferDetail`、`RecommendationRequestDetail` 一致，未批准时省略批准金额。
   - 审批门禁改为「不可见 → 404、可见但非负责人 → 403」，取消「先判负责人再判可见」的存在性泄露。
   - 抽出 `ApplicationViewScope` 共用查看范围，两个入口不再各写一份规则；编号解析收敛为 `parsePositiveNumber`。
   - `ApplicationAccessTest` 7 条全绿；`mvn clean verify` 80 条全绿（Failures 0，Errors 0）。
