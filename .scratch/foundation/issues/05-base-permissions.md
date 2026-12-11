# 05 提供登录、管理员及团队身份基础校验

Type: task
Status: resolved
Blocked by: foundation/04

## 目标

建立业务共用的登录与身份校验，区分管理员、团队负责人和普通成员。

依据本轮确认的地基范围。

## 涉及文件范围

权限判定、团队范围校验、受保护的验证入口、验收。

## 验收标准

- [x] 对需要登录的验证入口发送未登录请求，HTTP 返回 401。
- [x] 负责人能通过本团队验证，普通成员和外队负责人继续被拒绝。
- [x] 使用仅有平台管理员身份的账号进行负责人验证，无法取得所属团队的负责人权限。

## Answer

实现提交：`a9230a5`（foundation-05: 实现基础身份和团队权限校验），审查修复：`fa5bf0c`（foundation-05: code-review 修复）。

- 验证入口：`GET /api/v1/teams/{teamId}/owner-check`。未登录、会话无效或会话指向已删除账号返回 HTTP 401 + `Result(code="401")`；非该团队负责人返回 403 + `Result(code="403")`；成功返回 200、`Result(code="0")`，data 仅含 `teamId`。身份只取服务端会话，不接受请求参数、请求头或请求体指定当前用户。
- 当前账号读取：`CurrentAccountService.requireCurrentAccount(HttpServletRequest)` 读取 `HttpSession` 中的 `computenexus.accountId`（常量 `CurrentAccountService.SESSION_ACCOUNT_ID`），再按编号调用 `AccountService.findById` 回查账号；账号已不存在时清空会话并按 401 处理。`AuthController.me` 改为复用同一方法，登录契约与 03 一致。
- 权限校验：`PermissionService` 提供 `isAdmin`/`requireAdmin`、`isTeamOwner`/`requireTeamOwner`、`isActiveMember`/`requireActiveMember`。负责人校验直接比较该团队 `team.owner_account_id` 与当前账号编号，不要求存在成员关系；成员校验只认状态 `ACTIVE` 的 `team_membership` 记录；管理员标记不参与任何团队身份判定，`requireTeamOwner` 与 `requireActiveMember` 都不因管理员或负责人身份短路。
- 迁移：新增 `V4__add_admin_flag_and_team_membership.sql`，V1–V3 未改动。`ALTER TABLE account ADD COLUMN is_admin BOOLEAN NOT NULL DEFAULT FALSE`；`team_membership` 含 `team_id`、`account_id` 外键，`UNIQUE (team_id, account_id)`，`status VARCHAR(32) NOT NULL` 且不设默认值（漏写状态直接失败，避免悄悄成为有效成员）。状态取值沿用词汇表：`ACTIVE` 有效成员、`LEFT` 已退出、`REMOVED` 已移除、`ACCOUNT_DISABLED` 账号已禁用。
- 模型：`Account.isAdmin`（列名由字段名派生为 `is_admin`，未使用 `@Column`，避免显式列名在 H2 中大小写不匹配）、`TeamMembership` 与 `TeamMembershipStatus`、`TeamMembershipRepository.findByTeamIdAndAccountId`。
- 供 06 复用：套接字键仍为 `computenexus.accountId`；回读用 `GET /api/v1/teams/{teamId}/owner-check`（负责人 200）与库内 `team.owner_account_id`、`account.is_admin`、`team_membership.status`。种子只需写真实记录，不需要新的权限入口。
- 范围取舍：不存在的团队编号在 owner-check 上返回 403 而非 404，避免用响应区分团队是否存在；注册响应仍只有 `id`、`username`；未加成员增删入口与正式种子数据，分别留给团队成员票与 06。

## TDD 证据

1. 首轮红灯（编译）：先写 `PermissionCheckTest`（原 `BasePermissionTest`）四个验收用例并运行 `mvn test -Dtest=BasePermissionTest`，编译失败，`com.computenexus.domain.TeamMemberStatus` 与 `com.computenexus.service.PermissionService` 找不到符号共 10 处，另有两处测试自身未声明受检异常。
2. 次轮红灯（行为）：补齐 V4 迁移、领域与仓储、权限服务空实现、恒返回 200 的入口骨架后，Flyway 日志 `Successfully applied 4 migrations ... now at version v4`，`Tests run: 5, Failures: 4`。`ownerCheckWithoutValidSessionReturnsUnauthorized` 期望 401 实得 200（未校验会话）；`ownerCheckAllowsOnlyOwnerOfThatTeam` 期望 403 实得 200（未校验团队负责人）；`adminPassesAdminCheckButIsNotTeamOwner` 与 `activeMemberCheckRejectsInactiveAndOtherTeamRelationships` 在 `isAdmin`/`isActiveMember` 断言处 `Expecting value to be true but was false`。唯一通过的是 `membershipTableEnforcesUniquePairAndForeignKeys`，说明 V4 外键与组合唯一约束已生效。
3. 绿灯：补上会话身份读取、负责人与成员校验、401/403 转换后，`BasePermissionTest` 5/5 通过。
4. code-review 双轴审查后修复六处：① 术语对齐词汇表，`isPlatformAdmin`→`isAdmin`、「有效普通成员」→「有效成员」；② `TeamMember`/`team_member` 改为 `TeamMembership`/`team_membership`，与术语「团队成员关系」一致；③ V4 去掉 `status` 默认值，新增「漏写状态被拒」用例；④ 补「会话指向已删除账号返回 401」用例与 `REMOVED`、`ACCOUNT_DISABLED` 两种失效状态覆盖（测试 5→7）；⑤ 测试类更名 `PermissionCheckTest`；⑥ 修复 `@Column("is_admin")` 导致 H2 报 `Column "is_admin" not found`（显式列名未做大小写处理，实际列为 `IS_ADMIN`），回退为字段派生列名。
5. 修复后复跑：`PermissionCheckTest` 7/7 通过；全量 `mvn clean verify` 31 测试通过、0 失败、0 错误（原 24：注册 4、登录 4、探活 4、公共组件 5、账号服务 1、团队初始化 6；新增 7）。审查中未采纳的建议：两个 controller 的 `failure()` 映射重复，留待全局异常处理器票统一；`AccountRepository` 显式列清单保持既有风格。
