# 01 校验选型需求的本人范围

Type: task
Status: resolved
Blocked by: foundation/06

## 目标

保护个人选型需求及推荐结果的查询入口。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

登录与本人访问范围、选型需求查询、验收。

## 验收标准

- [x] 本人查询已有选型需求时返回 200 及对应条件和状态。
- [x] 未登录查询返回 AUTH_REQUIRED，其他账号查询相同编号返回 DEMAND_NOT_FOUND。

## Answer

实现提交：`0c0a060`（compute-recommendations-01: 实现选型需求本人查询）。提交隔离修复：`4e207ca`（见文末「提交协作」）。

- 入口：`GET /api/v1/recommendation-requests/{编号}`。身份只取服务端会话（`CurrentAccountService`，会话键 `computenexus.accountId`），不接受请求参数、请求头或请求体指定当前用户。未登录、会话无效或会话指向已删除账号返回 401 + `Result(code="AUTH_REQUIRED")`；编号不存在、非正整数或不属于当前账号一律返回 404 + `Result(code="DEMAND_NOT_FOUND")`，两种 404 的响应体完全一致，调用方无法据响应判断编号是否存在。
- 本人范围：查询走 `RecommendationRequestRepository.findByIdAndAccountId`，同一条 SQL 同时限定 `id` 与 `account_id`。仓储继承 Spring Data 的标记接口 `Repository` 而不是 `CrudRepository`，因此不存在 `findById`／`findAll` 这类可绕过本人范围的方法。代码中没有管理员分支：`account.is_admin` 不参与判定，管理员读取他人编号同样 404。
- 返回内容：`requestId`、`content`、`status`、`mustSatisfyConditions`、`sortPreferences`、`rentalDurationHours`、`budgetAmount`、`currency`、`recordedAt`。必须满足的条件与排序偏好按写入时的 JSON 结构原样返回（`JsonNode`），未填写时省略，本票不解释其语义。状态只有 `PENDING_INPUT`／`MATCHED`／`NO_MATCH` 三种，读取不做流转移。
- 迁移 `V7__create_recommendation_request.sql`：新增 `recommendation_request`，编号唯一（主键）、`account_id` 外键指向 `account`、`status` 与 `recorded_at` 不设默认值（漏写直接失败）、预算金额与币种成对约束（规格第 2 节要求输入预算时必须明确币种）。V1–V6 未改动；追问记录与推荐结果两张表留给 04、02 票，本票不建。
- 复用：`CurrentAccountService` 增加 `requireCurrentAccount(HttpServletRequest, ErrorCode)` 重载，地基入口继续返回数字码 `401`，本入口传入自己的 `AUTH_REQUIRED` 码，会话读取规则只有一处。其余沿用既有 `Result` 与 controller 内 `failure()` 映射，未引入新依赖、Lombok 或全局异常处理器。
- 错误码：`ErrorCode` 增加 `DEMAND_NOT_FOUND("DEMAND_NOT_FOUND", 404)` 与 `DEMAND_AUTH_REQUIRED("AUTH_REQUIRED", 401)`。后者与管理员入口共用 wire 码但独立声明，管理员票的错误码调整不会改变本入口契约。库内条件 JSON 损坏时按 `INTERNAL_ERROR` 返回统一错误体，消息不回显记录内容。
- 范围取舍：本票只做读取与权限。创建需求、硬条件筛选、排序偏好、追问、条件放宽留给 02–06；响应因此暂不包含追问记录与推荐结果（对应表由 04、02 建立）。
- 提交协作：`ErrorCode.java` 与并行票共享。实施期间 compute-offers-02 在另一会话提交，并把当时工作区中的 `DEMAND_NOT_FOUND` 一并带入其提交；本票按文件粒度提交时，工作区版本为隔离他人改动而临时去掉了两个管理员常量，导致 `0c0a060` 同时删除了 `ADMIN_AUTH_REQUIRED`／`ADMIN_FORBIDDEN`。已用 `4e207ca` 原样恢复，HEAD 的常量定义与 `AdminAccessGuard` 引用一致，未改写既有提交。

## TDD 证据

1. 首轮红灯（行为）：先写 `RecommendationRequestAccessTest` 三条验收（本人 200、未登录／无效会话 401、他人与他号 404 含管理员不加宽）并运行 `mvn -B test -Dtest=RecommendationRequestAccessTest`，`Tests run: 3, Failures: 0, Errors: 3`，根因 `JdbcSQLSyntaxErrorException: Table "RECOMMENDATION_REQUEST" not found`，测试夹具在写入阶段即失败，确认存储缺失。
2. 绿灯：补 V7 迁移、领域对象与状态枚举、只读仓储、查询服务与入口后，同一命令 3/3 通过；`mvn -B clean verify` 日志出现 `Successfully applied 7 migrations ... now at version v7`，全量 60 测试通过。
3. code-review 双轴审查后修复四处：① 仓储父接口由 `CrudRepository` 改为 `Repository`，去掉 `findById`／`findAll` 的越权读取入口（两轴同时指出注释与实际继承不符）；② 库内 JSON 损坏分支由 `IllegalStateException` 改为 `BizException(INTERNAL_ERROR)`，避免默认错误页缺失错误码；③ 401 不再复用 `ADMIN_AUTH_REQUIRED`，改为本功能独立声明的 `DEMAND_AUTH_REQUIRED`；④ 补「三种状态原样返回」与「预算与币种必须成对保存」两个用例，测试 3→5。
4. 修复后复跑：本票 5/5 通过；全量 `mvn -B clean verify` 62 测试通过、0 失败、0 错误（原 57：注册 4、登录 4、探活 4、公共组件 5、管理员采集记录 9、公开方案 7、权限 7、种子 10、账号服务 1、团队 6；新增 5），提交后再次复跑仍为 62/62。
5. 未采纳的建议：controller 内 `failure()` 与既有三个入口形状相近（第 4 份复制），留待全局异常处理器票统一；`parseRequestId` 与 `OfferQueryService.parseOfferId` 形状相近但错误口径不同（本入口 404、方案入口 400），合并会把两种契约绑在一起，故不合并；记录时间断言按同一 JVM 时区换算，测试进程内自洽。
