# 03 负责人移除成员并处理在途申请

Type: task
Status: resolved
Blocked by: foundation/06, compute-applications/07, expense-reporting/02

## 目标

负责人移除成员时同时处理该成员的在途申请。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。 本票以本轮确认的负责人直接添加和移除口径为准。算力申请的离队处理沿用既有规格。

## 涉及文件范围

移除入口、团队成员关系、申请取消与接手、验收。

## 验收标准

- [x] 移除成功后，一次成员查询可见关系为已移除，原成员请求团队权限接口被拒绝。
- [x] 查询该成员的申请可见原待审批与待修改申请已取消，原已批准及待费用确认申请已交接给团队负责人，原申请人仍保留。
- [x] 查询相关预算及历史时，已批准及待费用确认申请的原占用仍保留，已提交的历史记录没有丢失。

## Answer

实现提交：`ebe67aa`（team-membership-03: 实现负责人移除成员并处理在途申请），
审查修复：`b374231`（team-membership-03: code-review 修复）。分支 `team-membership-03`，
基于 `74fb338`（两批集成并通过全量测试的 main），未 push、未 reset、未 amend。

### 新增与扩展接口

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| POST | `/api/v1/teams/{teamId}/members/{membershipId}/removal` | 所属团队负责人移除普通成员。200 返回该关系的已移除状态；同一事务内处理在途申请 |
| GET | `/api/v1/teams/{teamId}/members` | 所属团队负责人分页回查本团队全部成员关系与状态（规格第 4 节；01、02 票均未实现，本票补齐） |

成员列表按关系编号升序，分页沿用 `PageQuery`（页码从 1、默认 20、最多 100），
响应复用 `TeamMembershipResponse`（编号、团队、账号、用户名、状态），已移除等历史关系照常返回。

### 移除口径（含开工前确认的三项）

1. **权限**：只允许所属团队负责人，经 `TeamMembershipAccessService.requireMemberManagementOwner`
   校验；目标团队只取路径值，管理员标记与其他团队负责人身份都不豁免。
2. **关系范围**：关系不存在、不属于路径上的团队、编号非法一律 404 `MEMBERSHIP_NOT_FOUND`，
   不区分「不存在」与「属于其他团队」，避免用编号探测他人团队的成员。
3. **负责人本人**（已确认）：目标关系属于负责人本人时 409 `INVALID_TRANSITION`。依据规格第 1 节
   「管理范围限于所属团队的普通成员」；负责人身份在 `team.owner_account_id`，不随成员关系变化。
4. **失效关系**：LEFT / REMOVED / ACCOUNT_DISABLED 与重复移除均为 409 `INVALID_TRANSITION`，
   状态保持原值，与 02 票「失效关系只经新邀请恢复」一致。
5. **事务**：成员关系用 `UPDATE ... WHERE id = ? AND status = 'ACTIVE'` 条件更新；0 行时整个事务回滚，
   申请、审批记录与预算不做任何改动。

### 在途申请处理（ADR 0004、算力申请规格 2.1）

| 申请状态 | 处理 | 持久化 |
| --- | --- | --- |
| 待审批、待修改 | 转为已取消 | 状态谓词流转 + 一条 `approval_record`（`action=CANCEL`，原因「负责人移除成员，未批准申请自动取消」，办理人为执行移除的负责人，`owner_self_review=false`，`approved_amount` 为空，每笔独立操作编号） |
| 已批准、待费用确认 | 交接 | 只把 `handler_account_id` 改为所属团队负责人，`applicant_account_id` 保留，状态、批准金额、占用、费用登记不变 |
| 已拒绝、已取消、已结算 | 保留历史 | 不做任何改写 |

- 取消复用 7-7 的状态与持久化规则：终态由条件更新保证，取消记录随详情/审批历史按时间升序回查；
  原先没有占用，不写预算流水、不释放额度。
- 离队处理不读写 `team_budget`、`project_budget`、`budget_transaction` 与 `expense`；
  方案和报价快照、申请金额与提交历史原样保留。
- 并发：每笔申请读取后按实际状态分派，条件更新影响 0 行时重新读取再分派，最多 3 次；
  仍持续变化则整体回滚（`INTERNAL_ERROR`），不留半处理结果。加锁顺序未被触碰——
  本票不锁预算行、不写流水。

### 数据与复用

- 无新增 Flyway 迁移：复用 V4 的 `team_membership`（组合唯一、`created_at` 为记录时间）与
  V15 的 `approval_record`；V1–V18 未改动。
- 新增 `TeamMembershipQueryRepository`（成员列表联查用户名与计数）、`MemberRemovalService`、
  `TeamMembershipQueryService`；`TeamMembershipRepository` 增加状态谓词更新，
  `ComputeApplicationRepository` 增加按成员取申请与离队交接两条语句；
  `TeamMembership` 增加展示用 `@Transient username`（与 `ComputeApplication` 的联表展示字段同形）。
- 复用 `TeamMembershipResponse`、`PageQuery`/`PageResponse`、`ApplicationApprovalRecordRepository`、
  `ComputeApplicationRepository#updateStatusIfCurrent`、`ClockProvider`。

### 权限与错误码

| 结果 | 条件 |
| --- | --- |
| 401（code `401`） | 未登录或会话失效（两个入口；沿用 01、02 票的数字码口径） |
| 403（code `403`） | 移除：非该团队负责人；列表：在团队范围内但不是负责人（有效成员） |
| 404 `MEMBERSHIP_NOT_FOUND` | 移除：关系不存在、属于其他团队、编号非正整数 |
| 409 `INVALID_TRANSITION` | 移除：目标是负责人本人、关系已失效、重复或并发移除 |
| 404 `TEAM_NOT_FOUND` | 列表：团队不存在，或当前账号不在该团队范围（含已离队的原成员） |
| 400 `INVALID_INPUT` | 两个入口：团队编号非正整数；列表另含页码/分页大小非法 |

### 范围与已知边界

- **成员列表入口**：本票按规格第 4 节补齐，验收要求「成员列表可回查」依赖它；权限与团队预算读取同口径
  （范围内非负责人 403、范围外 404），未给普通成员开放他人关系。
- **401/403 数字码**：沿用 01、02 票既有契约，未在本票单独改为规格第 4 节的 `AUTH_REQUIRED` / `FORBIDDEN`；
  改它需同步 01/02 的响应与测试，属跨票契约调整。
- **词汇表**：未新增词条。「离队」「接手」已在 ADR 0004 使用，「在途申请」为本票标题用语；
  主工作树存在 96 行未提交的词汇扩充，处理方式与 7-7 一致，避免与同一张表集成冲突。
- **取消记录组装**：与 7-7 的 `newCancellationRecord` 同形但未抽取——改动已验收的取消服务风险高于收益，
  7-7 已记录同一取舍；列表查询与移除服务各自保留 12 行参数解析，未为两处抽取公共工具。
- **未做**：团队邀请（邀请功能）、接手后的费用登记与结算（费用登记规格 8-4）、申请变更
  （09/10 票未进入基线）、账号禁用事件（账号功能）。原成员已租借的费用处理留给对应票。
- **未新增并发专项测试**：重复移除与权限失败已用 HTTP 覆盖；真正并发的状态竞争沿用 6-5 的口径。

### 验收证据

`DirectMemberRemovalTest`（真实内嵌容器 + H2 + Flyway + 真实登录，HTTP 级；申请由 02 票提交、
03 票退回、05 票批准、8-2 费用登记的真实入口产生；已结算历史没有对外结算入口，按既有测试口径
以库内状态模拟）：

1. `ownerRemovesMemberAndSettlesInFlightApplicationsInOneOperation`
   - 移除前：5 笔申请分别为待审批、待修改、已批准、待费用确认、已结算；两级占用 5682.00；
     快照 5 行、流水 6 行、费用 1 行留底。
   - `POST /teams/{A}/members/{id}/removal` → 200，`status=REMOVED`，编号/团队/账号/用户名回显。
   - 库内关系为 `REMOVED`，`created_at` 未被改写；`GET /teams/{A}/members` 回查同一关系为 `REMOVED`。
   - 待审批、待修改 → `CANCELLED`，各写一条 `CANCEL` 记录（办理人负责人、自审 false、批准金额空、
     原因含「移除」）；待修改此前的 `RETURN` 记录仍在（共 2 条）。
   - 已批准、待费用确认 → 经办人为负责人、原申请人为成员、状态与批准金额 1894.00 不变；
     已结算 → 状态、经办人、原申请人均不变。
   - 两级占用仍为 5682.00，流水 6 行、快照 5 行、费用行逐字段与移除前一致；
     `GET /teams/{A}/budget` 占用 5682.00、可用 14318.00，`GET .../projects/{P}/budget` 占用 5682.00、
     剩余 2318.00。
   - 详情回查：已批准申请可读、原申请人保留、经办人已交接；已取消申请带 2 条审批记录。
   - 原成员：预算查看 404 `TEAM_NOT_FOUND`、本人申请 404 `APPLICATION_NOT_FOUND`、成员列表 404 `TEAM_NOT_FOUND`。
2. `removalIsOwnerOnlyAndScopedToTeamWithoutPartialWrite`
   - 未登录 401；本团队普通成员、同队其他成员、其他团队负责人、仅管理员标记账号 403；
     其他团队关系、未知编号、`abc` 均 404 `MEMBERSHIP_NOT_FOUND`；团队编号 `abc` 400 `INVALID_INPUT`。
   - 全部失败后关系仍 `ACTIVE`，申请仍待审批、经办人未变、无审批记录、两级占用 0。
3. `inactiveRemovedOrOwnerMembershipIsRefusedWithoutTouchingApplications`
   - LEFT / REMOVED / ACCOUNT_DISABLED 各返回 409 并保持原状态；负责人本人关系 409；
     重复移除首次 200、再次 409，不新增关系或记录。
4. `memberListIsOwnerOnlyPagedAndValidated`
   - 负责人分页：`pageSize=1` 两页、`totalItems=2`、`totalPages=2`，默认页码 1/每页 20。
   - 未登录 401；有效成员 403；其他团队负责人与无团队身份账号 404 `TEAM_NOT_FOUND`；
     未知团队 404；`page=0`、`pageSize=101`、团队编号 `abc` 均 400 `INVALID_INPUT`。
5. `applicantCancellationEntryKeepsItsPermissionBoundary`
   - 负责人代成员取消待审批申请仍 403 `FORBIDDEN`；成员本人取消仍 200，7-7 权限边界未放宽。

## TDD 证据

1. **红灯**：先写 `DirectMemberRemovalTest` 的 5 条 HTTP 验收用例，运行
   `mvn -B -o -Dtest=DirectMemberRemovalTest test` → `Tests run: 5, Failures: 3, Errors: 1`。
   三个失败用例与一条错误全部落在入口不存在：移除与列表请求得到容器默认 404，守卫用例读到空 `code`，
   证明缺失的是两个映射本身而不是断言写错。同时暴露一处夹具自身问题——快照列名写成 `revision_no`
   （V14 实际列为 `revision`，H2 报列不存在），先修正夹具再继续。
2. **绿灯**：补 `ErrorCode` 两个成员关系错误码、`TeamMembershipRepository#updateStatusIfCurrent`、
   `TeamMembershipQueryRepository`、`MemberRemovalService`、`TeamMembershipQueryService` 与控制器两个映射后，
   `DirectMemberRemovalTest` 5/5 通过。
3. **首轮全量**：`mvn -B -o clean verify` → 311 测试、0 失败、0 错误（基线 306 + 本票 5），BUILD SUCCESS。
4. **code-review 双轴（Standards / Spec 并行）**：Spec 轴确认主流程与四项在途状态、已结算历史、
   原申请人/经办人、两级占用、费用与快照均无缺失；Standards 轴提出命名、权限口径与输入解析问题。
   已修四处：① 成员列表权限改为与团队预算读取同口径（范围内非负责人 403、范围外含已离队原成员 404）；
   ② 两个新增入口的团队编号统一由入口解析，非法编号返回 400 `INVALID_INPUT`，不再落到容器默认 400；
   ③ `settleInFlightApplications` / `settleOne` 改名 `handleInFlightApplications` /
   `handleOneInFlightApplication`，避免与词汇表「已结算」混淆；④ 补预算接口的两级占用断言。
   保留并记录：401/403 数字码沿用 01/02、取消记录组装与 7-7 同形未抽取、词汇表不与非本票的
   96 行扩充争同一张表、有限重试与 `INTERNAL_ERROR` 沿用取消服务对内部不一致的口径。
5. **复测**：修复后 `DirectMemberRemovalTest` 5/5 通过；`mvn -B -o clean verify` 全量
   **311 个测试，0 失败，0 错误，BUILD SUCCESS**。
