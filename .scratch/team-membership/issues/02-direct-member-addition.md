# 02 负责人按唯一用户名直接添加成员

Type: task
Status: resolved
Blocked by: foundation/06, team-membership/01

## 目标

负责人按唯一用户名定位已注册账号，并直接建立有效团队成员关系。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。 本票以本轮确认的负责人直接添加和移除口径为准。算力申请的离队处理沿用既有规格。

## 涉及文件范围

直接添加入口、用户名查找、团队成员关系、验收。

## 验收标准

- [x] 负责人输入系统内已存在的唯一用户名，HTTP 返回添加结果，数据库可查询到有效团队成员关系。
- [x] 用户名不存在时请求失败，数据库中既无新账号也无新成员关系。
- [x] 重复添加同一成员不会新增第二条当前关系，添加不产生邀请记录。

## Answer

实现提交：`5a2ec87`（team-membership-01: 实现负责人直接添加成员），审查修复：`490b334`（team-membership-01: code-review 修复）。分支 `team-membership-01`，基于 `cac11c1`，未 push。

### 验收入口

- `POST /api/v1/teams/{teamId}/members`，请求体 `{"username": "<唯一用户名>"}`。
- 首次新建 ACTIVE 关系返回 201；重复添加已是 ACTIVE 的成员幂等返回 200 与同一关系编号。两者均为 `Result(code="0")`，data 含 `id`、`teamId`、`accountId`、`username`、`status`。
- 失败响应均含错误码与原因：未登录或会话失效 401；非该团队负责人（普通成员、仅有平台管理员标记的账号、其他团队负责人、不存在的团队）403；用户名为空 400；用户名不存在 404 + `USER_NOT_FOUND`；已有失效关系 409。
- 负责人判定先于用户名查询：无权调用者无法借本接口探测某个用户名是否已注册。

### 实现要点

- 复用 `TeamMembershipAccessService.requireMemberManagementOwner` 做权限入口，复用 `AccountRepository.findByUsernameIgnoreCase` 做已注册账号定位：首尾空格去除、不区分大小写，与账号注册的判重口径一致；不创建新账号。
- 只在 `team_membership` 插入 `(team_id, account_id, ACTIVE)`；沿用既有 `UNIQUE (team_id, account_id)` 组合唯一约束，未新增 Flyway 迁移，V1–V6 未改动。
- 已确认规则：失效关系（LEFT / REMOVED / ACCOUNT_DISABLED）一律 409 拒绝并保持原状态；重复有效成员 200 幂等。并发下唯一约束兜底后重查，若竞态行尚不可见返回 409，不让持久层异常漏成无错误码的 500。
- 错误码只追加 `USER_NOT_FOUND`，位于既有常量之后；未改动或重排其他分支已加入的共享错误码结构。
- 未实现邀请、注册新账号与移除成员；未新增只供测试用的 HTTP 端点。

### 已知边界

- 「添加不产生邀请记录」在当前分支不可直接断言：V1–V6 没有团队邀请表（该表属邀请功能），本票也未新增。测试以「成员关系恰一条、账号数不变、返回关系编号与库内一致」证明添加只产生这一条业务记录。
- 负责人把本人直接添加为成员未被规格禁止，也未特殊处理；01 的「负责人身份独立于成员关系」不变。
- 并发添加的可见性取决于数据库隔离级别；未提交的竞态行不可见时返回 409，调用方可重试。
- 未新增 ADR、未扩充词汇表：失效关系只是非 ACTIVE 状态的集合描述，不是新领域概念；「失效关系仅经新邀请恢复」沿用规格第 2 节既有规则，本轮由用户确认其适用于直接添加。
- 审查提出但未采纳：抽取 `trimToNull` 公共工具、合并两个集成测试的数据库夹具、为兼容分支补 ADR/术语——均会改动本票之外的既有文件或流程，留待专项整理。

## TDD 证据

1. 首轮红灯（行为）：先写 `DirectMemberAdditionTest` 的 9 个 HTTP 验收用例并运行 `mvn -B -q test -Dtest=DirectMemberAdditionTest`，`Tests run: 9, Failures: 9, Errors: 0`。9 条全部停在入口不存在：期望 201 / 400 / 401 / 403 / 404 / 409，实得 Spring 默认 404；`USER_NOT_FOUND` 断言读到空字符串。测试只走 HTTP，故未引用尚未创建的类，编译不失败，红灯直接落在行为上。
2. 绿灯：补 `ErrorCode.USER_NOT_FOUND`、`AddMemberRequest`、`TeamMembershipResponse`、`MemberAdditionResult`、`TeamMembershipService.addMember` 与 `TeamController` 的 POST 入口后，`DirectMemberAdditionTest` 9/9 通过。
3. 首轮全量：`mvn clean verify` 63 测试通过、0 失败、0 错误（原 54：注册 4、登录 4、探活 4、公共组件 5、账号服务 1、团队初始化 6、权限 7、公开方案 7、种子 10；新增 9）。
4. code-review 双轴审查后修复三处：① 失效关系由只测 LEFT 改为 LEFT / REMOVED / ACCOUNT_DISABLED 参数化；② 控制器 5 次取值链收敛为 `TeamMembershipResponse.from(...)`；③ 并发兜底不再把 `DuplicateKeyException` 原样抛出，改为 409 业务异常，保证错误响应仍含错误码与原因。
5. 修复后复跑：`DirectMemberAdditionTest` 11/11 通过；全量 `mvn clean verify` 65 测试通过、0 失败、0 错误（原 54 + 新增 11）。
