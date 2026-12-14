# 01 校验本人记录和所属团队的查看范围

Type: task
Status: resolved
Blocked by: foundation/06, team-membership/03

## 目标

通过当前团队身份限制团队租借记录的可见范围。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

团队租借记录的读取权限、验收。

## 验收标准

- [x] 普通成员仅看到本人记录，所属团队负责人可查该团队多人的记录。
- [x] 成员被移除后查询原团队返回不可查看，其他团队的负责人也无法读取该记录。

## Answer

- 基线 `6876dd4` 已包含 `foundation/06` 的实现 `6193871` 及 `team-membership/03` 的审查修复 `b374231`。两张前置票在基线中均为 `resolved`。
- 实现提交 `cc3271dabd72ea2ed272f4810d1861b8f060de31`。
- 审查修复 `263fa5d2dc83e9cec6a9a000de7175f78165cfd4`，明确列表权限方法名，并用对记录有权的负责人会话验证路径团队不匹配时仍被拒绝。
- 列表复用 `RentalHistoryAccessService.requireListApplicantFilter`。普通成员返回必须应用的本人申请人条件。负责人返回 `null`，表示该团队内不限申请人。调用方始终按路径团队限定查询。
- 详情复用 `RentalHistoryAccessService.requireRecord`。按路径团队与申请编号校验归属，复用 `ApplicationViewScope`，通过后返回对应算力申请。
- 合入后沿用现有启动方式，无需新增迁移或配置。正式列表、筛选与分页、完整详情和费用更正展示由后续票接入。

### 验收证据

`RentalHistoryAccessTest` 使用真实内嵌 Tomcat、H2 和 Flyway。经正式 HTTP 接口注册、登录、添加及移除成员，算力申请通过数据库夹具准备。测试专用 HTTP 入口调用权限服务，验收查看范围与错误响应。

| 场景 | 验收结果 |
| --- | --- |
| 普通成员读取本人记录 | 详情授权通过，列表返回本人账号编号作为申请人范围 |
| 同队普通成员读取他人记录 | `404 RENTAL_RECORD_NOT_FOUND` |
| 所属团队负责人 | 两名不同成员的详情均授权通过，列表范围覆盖该团队 |
| 跨团队负责人 | 列表 `404 TEAM_NOT_FOUND`，详情 `404 RENTAL_RECORD_NOT_FOUND`。路径团队与记录归属不符时，即使调用方原本有权读取这笔记录也返回 `404 RENTAL_RECORD_NOT_FOUND` |
| 被移除成员继续使用原会话 | 成员关系变为 `REMOVED`。原团队列表 `404 TEAM_NOT_FOUND`，本人详情 `404 RENTAL_RECORD_NOT_FOUND`。所属团队负责人仍可读取该记录 |
| 未登录 | 列表和详情均为 `401 AUTH_REQUIRED` |

## TDD 证据

1. 单笔权限先写 HTTP 验收。运行 `mvn -B -Dtest=RentalHistoryAccessTest test` 因权限服务缺失而编译失败。加入单笔校验后通过 1 项。
2. 列表范围先补 HTTP 验收。运行同一命令因列表权限方法缺失而编译失败。加入列表校验后通过 2 项。
3. `mvn -B clean verify` 通过 375 项，0 失败、0 错误、0 跳过。验收库 Flyway 迁移到 V23。
4. 双轴 `code-review` 中，规范轴提出方法命名和路径团队归属断言各一项，均已修复。规格轴未发现缺项。
5. 审查后运行 `mvn -B -Dtest=RentalHistoryAccessTest,ApplicationAccessTest,DirectMemberRemovalTest test`，通过 14 项，0 失败、0 错误、0 跳过。
