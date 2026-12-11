# 04 初始化团队并建立负责人身份

Type: task
Status: resolved
Blocked by: foundation/03

## 目标

通过持久化的团队初始化入口，将已有账号设为所属团队的负责人。

依据本轮确认的地基范围。

## 涉及文件范围

团队初始化、负责人关联、持久化约束、验收。

## 验收标准

- [x] 对已存在账号完成团队初始化，通过数据库查询可核对团队、账号与所属负责人关联。
- [x] 指定不存在的账号时，初始化返回失败，数据库中不新增孤立的负责人关联。

## Answer

实现提交：`f14ae8a`（foundation-04: 初始化团队并关联负责人账号）。

- 迁移：新增 `V3__create_team.sql`，V1、V2 未改动。`team` 表字段为编号（自增主键 `id`，沿用 account 的编号口径）、`name`、`owner_account_id`、`simulated_business_data`、`created_at`。
- 负责人归属：`owner_account_id BIGINT NOT NULL`，外键 `fk_team_owner_account` 引用 `account(id)`。团队负责人只落在 `team` 上，`account` 不增加全局「团队负责人」标记；同一账号负责多个团队、团队重名都不受限制，唯一约束只有主键（团队编号）。
- 模拟业务数据：`simulated_business_data BOOLEAN NOT NULL DEFAULT FALSE`，实体 `Team` 与 `TeamRepository` 已可读写该标记，种子数据由 06 票置位；本票初始化的团队为 FALSE。
- 入口：`TeamService.initializeTeam(name, ownerAccountId)`，应用内部方法，无 HTTP 接口。名称去首尾空格后为空或超过 255 字符返回 400；先复用 `AccountRepository.findById` 核对团队负责人，账号不存在返回 404「团队负责人账号不存在」；`@Transactional` 内校验通过才插入，失败不落任何团队记录。
- 约束分层：服务校验之外，数据库外键独立拒绝引用不存在账号的写入，避免绕过入口时留下孤立关联。
- 范围：未加公开创建团队接口、普通成员关系、角色鉴权和种子数据，留给后续票。`Team` 为 Spring Data JDBC 实体，无 Lombok；`TeamRepository` 在 `mapper` 包。
- 已知取舍：`trimToNull` 与 `AccountService` 同名私有方法形状相同，为不改动 02/03 已交付代码暂未提取到公共类。根目录 `GLOSSARY.md` 在工作区已有未提交的术语改动（含「团队」「团队负责人」「模拟业务数据」），按开工前状态原样保留，未纳入本票提交。

## TDD 证据

1. 首次红灯：先写 `V3__create_team.sql` 与 `TeamInitializationTest`（4 个用例），运行 `mvn test -Dtest=TeamInitializationTest` 编译失败，`com.computenexus.domain.Team` 与 `com.computenexus.service.TeamService` 找不到符号（4 处）。
2. 行为红灯：补齐 `Team`、`TeamRepository` 与只校验账号、未落库的入口骨架后复跑，`Tests run: 4, Failures: 2`。`initializationLinksExistingAccountAsTeamOwner` 在 `team.getId()` 处报 `Expecting actual not to be null`（返回的是未持久化实体）；`blankTeamNameIsRejectedBeforePersisting` 报 `Expecting code to raise a throwable`。同次日志显示 Flyway `Successfully applied 3 migrations ... now at version v3`。另两个用例此时已通过：账号不存在被拒、外键拒绝直写。
3. 绿灯：入口补上名称校验与 `teamRepository.save` 后 `TeamInitializationTest` 4/4 通过。
4. code-review 双轴审查后修复四处：① 补名称长度校验（对齐 `AccountService` 对 VARCHAR(255) 的显式处理，避免持久层异常穿透）；② 删除 `Team` 构造器中恒为 `false` 的 `simulatedBusinessData` 参数；③ 补「只要求团队编号唯一（同名团队、同账号多团队）」与「模拟业务数据标记经仓储往返」两个用例，测试 4→6；④ 提示语与 JavaDoc 统一使用术语「团队负责人」。修复后 `TeamInitializationTest` 6/6 通过。
5. 全量 `mvn clean verify`：24 测试通过，0 失败、0 错误（原 18 个：注册 4、登录 4、探活 4、公共组件 5、账号服务 1；新增团队初始化 6）。审查修复后复跑仍为 24 通过。
