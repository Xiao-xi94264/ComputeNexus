# 02 校验管理员接口权限

Type: task
Status: resolved
Blocked by: foundation/06

## 目标

把地基的身份校验接到算力租赁方案的管理员接口。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

管理员访问校验、采集记录查询、验收。

## 验收标准

- [x] 未登录请求 GET /api/v1/admin/collection-runs 返回 401 AUTH_REQUIRED。
- [x] 普通成员或仅有团队负责人身份的账号调用同一接口返回 403 FORBIDDEN。
- [x] 管理员调用同一接口返回可查看的采集记录或空列表。

## Answer

实现提交：`cb8ec7a`（compute-offers-02: 校验采集记录管理员访问权限）。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| GET | `/api/v1/admin/collection-runs` | 可选 `platform`（第三方平台名称）、`page`（从 1 开始，默认 1）、`pageSize`（默认 20，上限 100） | 200，`Result` 包 `{items, page, pageSize, totalItems, totalPages}` | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN` |

`items` 元素字段：`collectionRunId`、`platformName`、`recordedAt`、`status`、`reason`、`offerId`。字段取自规格第 3 节的采集记录，`reason` 只在有说明时出现；`status` 与 `reason` 的取值随 11、12 票的采集结果确定，本票只固定字段。

### 管理员门禁的复用方式

- 复用的门禁是 `AdminAccessGuard.requireAdmin(HttpServletRequest)`：固定顺序为
  `CurrentAccountService.requireCurrentAccount` 取服务端会话中的账号 → `PermissionService.requireAdmin` 校验 `account.is_admin` → 返回后才执行查询。会话身份、账号回查和管理员判定全部沿用 05 的实现，本类不新增身份来源，也不接受请求参数、请求头或请求体指定当前用户。
- 后续管理员接口直接注入本类，在查询或写入之前调用一次即可：401/403 的语义与错误码由门禁统一产出，各入口不需要重复映射。本票只新增这一个入口。
- 错误码映射只在门禁内发生一次：`CurrentAccountService` 抛 `UNAUTHORIZED`、`PermissionService.requireAdmin` 抛既有 `FORBIDDEN`，门禁按失败点换成规格第 4 节的符号码，因此 `/auth/me`、`/owner-check` 不经过本类，继续返回数字码 `401`／`403`（由独立用例守住）。
- `ErrorCode` 新增两个常量：`ADMIN_AUTH_REQUIRED`（code `AUTH_REQUIRED`，401）、`ADMIN_FORBIDDEN`（code `FORBIDDEN`，403）。两者用同一前缀成对命名；既有 `FORBIDDEN`（code `403`）保持不动——规格第 4 节要求管理员接口返回符号码，而地基入口的契约是数字码，两种 code 必须并存。
- 团队负责人不获得管理员权限：`demo-owner` 走 `PermissionService.requireAdmin` 只看 `is_admin`，返回 403 `FORBIDDEN`；管理员标记也不参与任何团队身份判定，与 05 的口径一致。

### 分页与空页边界

- 分页约定抽为 `dto/PageQuery`（页码从 1 开始、默认 20、上限 100），公开方案列表改为复用同一实现；报错文案、空白视为未传、`totalPages` 在无记录时为 0、`offset` 用 long 计算防溢出，逐条与 01 的旧实现等价，01 的 7 个用例保持全绿。
- 采集记录表尚未建立（由 11 票建表并写入），本入口返回统一结构的空页：`items` 为空数组、`totalItems` 与 `totalPages` 为 0，`page`／`pageSize` 按入参回显；页码超过总页数仍是 200 空页，而不是 404 或错误响应。没有新建表、没有迁移，实际数据读取留给 2-11。
- `platform` 按规格第 4 节作为入参接收，采集记录表落地前没有可筛选的数据，因此不改变空页结果；11 票接入读取后在同一入口生效。
- 门禁先于入参校验与查询：未登录时 `?page=0` 返回 401、普通成员返回 403，都不会被改判为 400，也不会读到任何记录。

### 复用的既有件与边界

- 沿用 `CurrentAccountService`、`PermissionService`、`Result`、`ErrorCode`、`BizException`、`PageResponse`；未新增依赖、未引入 Lombok、未改分层（controller → service → dto）。
- 只做门禁与该受保护查询入口：平台登记、自动采集、采集记录写入、相关迁移均未涉及；公开 `/offers` 列表与详情不读会话，匿名访问不变。
- 未采纳的审查建议：① `failure()` 现为第 4 份拷贝，与 01、05 的记录一致，留待全局异常处理器票统一；② 测试内 `login`／`get` 辅助与 `PermissionCheckTest` 同形，抽公共夹具属独立改动；③ `PageQuery` 与 `OfferQueryService` 各保留一个 4 行级 `parseInt`／`invalidInput`，抽出会新增比重复更大的共享面。
- 环境说明：实现期间另一会话在同一工作区并发开发 `compute-recommendations`（`RecommendationRequest*`、`V7` 迁移，并改动 `CurrentAccountService`），共用 `target/` 使一次 `mvn clean verify` 失效（`Unable to find a @SpringBootConfiguration`）。全量证据改由 `HEAD + 本票 8 个文件` 的隔离副本取得；提交只含本票路径，`GLOSSARY.md` 的既有改动与 `CurrentAccountService.java` 的他人改动均未暂存。

## TDD 证据

1. 基线：开工前 `mvn -B -o clean verify` 48 个测试通过、0 失败、0 错误。
2. 首轮红灯：先写 `AdminCollectionRunAccessTest`（真实内嵌容器 + 真实 H2 + Flyway，`RANDOM_PORT`；用 foundation/06 的 `FoundationSeedService.load` 写入演示账号，密码运行时随机生成，再经 `POST /api/v1/auth/login` 取得真实会话 Cookie），运行 `mvn -B -o test -Dtest=AdminCollectionRunAccessTest`：`Tests run: 4, Failures: 4`，四处断言分别为 `expected: 401 but was: 404`、`expected: 403 but was: 404`、`expected: 200 but was: 404`、`expected: 400 but was: 404`——入口尚未建立，红灯落在验收行为上而非测试自身。
3. 绿灯：补 `ErrorCode` 两个符号码、`AdminAccessGuard`、`CollectionRunQueryService`（空页）、`AdminCollectionRunController`、`CollectionRunListItem` 与 `PageQuery` 后，同一命令 4/4 通过；与 `PublicOfferViewsTest` 合跑 11/11 通过，说明分页抽取未改变公开接口行为。
4. code-review 双轴审查本票 8 个文件：
   - Standards 轴 1 处硬性：`ADMIN_FORBIDDEN` 与 `AUTH_REQUIRED` 前缀不对称，易与既有 `FORBIDDEN`（数字码）混读 → 改为成对的 `ADMIN_AUTH_REQUIRED`／`ADMIN_FORBIDDEN`。
   - Standards 轴判断题采纳 2 处：`requireAdmin` 返回 `Account` 但调用方未使用、`map(expected, replacement)` 的比较分支当前不可达 → 改为 `void`，并在两个 `catch` 里按确定的失败点直接换码。
   - Standards 轴 Divergent Change：单个用例混验分页、门禁顺序、公开接口与既有码 → 拆成 8 个单一职责用例（无 Cookie/无效 Cookie、已删除账号、成员与负责人、管理员空页、分页边界与平台参数、非法分页、门禁先于查询、公开匿名与既有码各一），并补 05 已有的「会话指向已删除账号返回 401」覆盖。
   - Standards 轴测试耦合：`demoTeamId` 原按 `owner_account_id` 联接表结构 → 改为按种子团队名称单列查询。
   - Spec 轴核查通过项：门禁确在查询之前（成员传 `?page=0` 得 403 而非 400 可证）；`demo-owner` 为 403；非法分页 400 `INVALID_INPUT`；空页结构与 `PageResponse` 一致；`/auth/me`、`/owner-check` 数字码未变；`/offers` 仍匿名可访问；未新增迁移、未越界到 2-11。
   - Spec 轴提示项：`platform` 接收后暂不生效（规格允许数据读取留给 2-11），已在接口与服务的注释、本 Answer 中写明；`PageQuery` 触达 01 的实现属内部等价抽取，已由 01 用例回归守住。
5. 修复后复跑：本票 `Tests run: 9, Failures: 0, Errors: 0`；隔离副本 `mvn clean verify` **57 个测试通过、0 失败、0 错误**（原 48 + 新增 9），注册、登录、权限、种子、公开方案与迁移测试全部保持通过。
