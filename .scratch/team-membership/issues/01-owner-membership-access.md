# 01 校验负责人管理所属团队成员的权限

Type: task
Status: resolved
Blocked by: foundation/06

## 目标

将地基权限校验接到直接添加和直接移除操作，限定在负责人的所属团队。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。 本票以本轮确认的负责人直接添加和移除口径为准。算力申请的离队处理沿用既有规格。

## 涉及文件范围

成员操作权限、所属团队校验、验收。

## 验收标准

- [x] 所属团队负责人具备对应团队的成员管理权限。
- [x] 普通成员、仅有平台管理员身份的账号或其他团队负责人调用管理操作时，HTTP 返回权限拒绝且成员关系不变。

## Answer

实现提交：`3320953`（team-membership-01: 实现负责人成员管理权限入口），审查修复：`6ac5b03`（team-membership-01: code-review 修复）。分支 `team-membership-01`，基于 `5309382`，未 push。

### 验收入口

- HTTP：`GET /api/v1/teams/{teamId}/owner-check`。本票的成员管理权限入口在正式代码中的唯一调用方就是这个入口，两者共用同一方法，因此它的 200 / 401 / 403 即成员管理操作的判定结果。未登录、会话无效或会话指向已删除账号返回 401 + `Result(code="401")`；非该团队负责人返回 403 + `Result(code="403")`；负责人返回 200 + `Result(code="0")`，data 仅含 `teamId`。
- Java：`TeamMembershipAccessService.requireMemberManagementOwner(Long teamId, HttpServletRequest request)`。通过时返回当前账号（供上层记录操作人），未登录抛 401，非负责人抛 403。02、03 票的成员增删处理器直接调用该方法即可，不必各自重复读取会话与校验负责人。
- 成员增删处理器尚未实现，本票未新增任何只供测试用的 HTTP 端点：验收测试走上述正式入口，并在 Java 层用带会话的服务端请求直接调用同一方法，验证拒绝以 `BizException(FORBIDDEN)` 形式出现。

### 实现要点

- 组合既有两处能力，不重复实现判定：`CurrentAccountService.requireCurrentAccount` 只从服务端会话读取当前账号；`PermissionService.requireTeamOwner` 按目标团队的 `team.owner_account_id` 判定负责人。
- 目标团队只取请求指定值，不从当前账号的成员关系反推；负责人资格不看成员关系，不要求另有 `team_membership` 的 `ACTIVE` 记录（负责人一般不建成员关系，见 foundation/05、06）。
- 平台管理员标记与其他团队的负责人身份都不豁免：`requireTeamOwner` 不因 `is_admin` 短路，同一账号在其他团队仍返回 403。
- 本入口只做判定，不读写成员关系；未新增成员表、未新增 Flyway 迁移，V1–V6 未改动。直接添加、直接移除与在途申请处理留给 02、03。
- `TeamController.ownerCheck` 改为调用本入口，行为与 foundation/05 完全一致；`PermissionCheckTest` 的断言未改。
- 验收使用真实登录会话与真实持久化团队、成员关系：负责人无成员记录仍通过；普通成员、仅管理员标记账号、其他团队负责人均 403；每次拒绝前后 `team_membership` 全表快照一致。
- code-review 后收敛四处：删除测试上下文中的探针控制器（带 `@RestController` 会污染同一 JVM 内其他测试上下文，且为 02、03 提前定型接口）；术语回到词汇表的「负责人」，`manager` 改为 `owner`；HTTP 夹具抽为 `src/test/java/com/computenexus/support/AccountSessionFixture.java`，与 `PermissionCheckTest` 共用，去掉约 90 行重复；快照断言改用 `TeamMembershipStatus` 枚举比较。
- 审查未采纳：① 不存在的团队返回 403 而非 404——沿用 foundation/05 已记录的取舍，避免用响应区分团队是否存在；② 未把入口并入 `PermissionService`——并入会让权限服务依赖 `HttpServletRequest`，破坏「权限服务不碰 HTTP」的既有分层；③ 「拒绝后成员关系不变」只能证明本入口不写库，真正的状态变更属 02、03 范围。

## TDD 证据

1. 首轮红灯（编译）：先写 `OwnerMembershipAccessTest`（6 个验收用例）与测试入口控制器，运行 `mvn -B -q test -Dtest=OwnerMembershipAccessTest`，编译失败——`com.computenexus.service.TeamMembershipAccessService` 找不到符号共 3 处（控制器 import、字段与构造器参数）。
2. 次轮红灯（行为）：补上「只读会话、尚未校验负责人」的空实现后复跑，`Tests run: 6, Failures: 5, Errors: 0`。5 条拒绝用例均在 `expected: 403` 处失败、实得 200（普通成员、仅管理员账号、其他团队负责人、伪造请求头、不存在的团队）；唯一通过的正是负责人放行用例，说明红灯点在负责人判定而不是会话读取。
3. 绿灯：补上 `permissionService.requireTeamOwner(teamId, account.getId())` 并让 `TeamController` 复用入口后，`OwnerMembershipAccessTest` 6/6、`PermissionCheckTest` 7/7 通过；全量 `mvn clean verify` 54 测试通过、0 失败、0 错误。
4. code-review 双轴审查后修复四处：删探针端点改用正式入口（含污染同 JVM 测试上下文的隐患）；`requireMemberManager`/`managerAccountId` 改为 `requireMemberManagementOwner`/「负责人」口径；抽出 `AccountSessionFixture` 并在 `PermissionCheckTest` 一并替换；`membershipStatusOf` 返回 `TeamMembershipStatus` 而非字符串。
5. 修复后复跑：全量 `mvn clean verify` 54 测试通过、0 失败、0 错误（原 48：注册 4、登录 4、探活 4、公共组件 5、账号服务 1、团队初始化 6、权限 7、公开方案 7；新增 6）。
