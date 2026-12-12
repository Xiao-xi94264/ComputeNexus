# 03 登记第三方平台

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/02

## 目标

管理员录入第三方平台，保留其来源与适用报价有效期。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

第三方平台维护、控制台、验收。

## 验收标准

- [x] 通过 POST /api/v1/admin/platforms 登记平台，响应带平台编号和适用报价有效期。
- [x] 重复登记相同来源链接返回 PLATFORM_EXISTS，数据库中只有原记录。
- [x] 未登录请求返回 401 AUTH_REQUIRED、无管理员权限的请求返回 403 FORBIDDEN，两者都不写入平台记录。
- [x] 成功登记的来源链接与报价有效期可在库内回查；未指定有效期时按默认 24 小时落库。
- [x] 不合规来源链接返回 422 INVALID_SOURCE 且不写库；数据库唯一约束保留为最终兜底。

## Answer

实现提交：`6c56123`（compute-offers-03: 实现管理员登记第三方平台）。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/admin/platforms` | JSON 体：`name`、`sourceUrl`、可选 `quoteValidityHours` | 201，`Result` 包 `{platformId, name, sourceUrl, quoteValidityHours}` | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、409 `PLATFORM_EXISTS`、422 `INVALID_SOURCE` |

- `quoteValidityHours` 是落库后的生效值：省略或为 `null` 时取 24。响应同时回显 `name` 与 `sourceUrl`，便于核对本次登记内容；平台编号为 `platform.id`。
- 只新增登记入口。修改有效期（09 票）、GPU 型号（04 票）、报价（07 票）等仍由对应票完成，本票未新增读取、改名或更新接口。
- 未新增迁移：直接复用 V6 `V6__create_offer_catalog.sql` 的 `platform` 表（`id`、`name`、`source_url`、`quote_validity_hours`、`uk_platform_source_url`）。

### 门禁与分层

- 注入既有 `AdminAccessGuard.requireAdmin(HttpServletRequest)`，在调用登记服务之前执行一次：未登录映射 `AUTH_REQUIRED`（401），已登录但无 `is_admin` 映射 `FORBIDDEN`（403）。本类不新增身份来源，也不接受请求参数、请求头或请求体指定当前用户。
- 门禁先于入参校验与写库：普通成员提交不合规来源仍返回 403 而不是 422，未登录提交合法请求体返回 401，两者库内 `platform` 行数均为 0（各由用例守住）。
- 分层沿用 controller → service → mapper：`AdminPlatformController`、`PlatformRegistrationService`、`PlatformRepository`（Spring Data JDBC `CrudRepository`）与 `Platform` 领域对象；只使用 `Result`、`BizException`、`ErrorCode`，未引入新依赖、未引入 Lombok。
- `ErrorCode` 新增两项：`PLATFORM_EXISTS`（code `PLATFORM_EXISTS`，409）与 `INVALID_SOURCE`（code `INVALID_SOURCE`，422）。前者只属本入口；后者按规格第 4 节在平台、GPU 型号、方案、报价、入口维护各入口使用同一符号码。并行分支已有的 `DEMAND_NOT_FOUND`、`DEMAND_AUTH_REQUIRED`、`ADMIN_*`、`INVALID_INPUT` 全部保留未动。

### 校验与判重口径

- 名称：去除首尾空白后必须有值，长度不超过列上限 255；不满足返回 400 `INVALID_INPUT`。
- 来源链接：去空白后必须是带主机的绝对地址，协议只接受 http/https，长度不超过列上限 1024；空白、相对地址、`ftp:`／`javascript:` 等其他协议、缺少主机的地址一律 422 `INVALID_SOURCE`。判定用 `java.net.URI` 解析 + 协议白名单 + 非空主机三段校验，不引入 URL 抓取或网络访问。
- 报价有效期：显式给出时必须为大于 0 的整数小时，否则 400 `INVALID_INPUT`；未给出取 24。本票只把该值落在 `platform.quote_validity_hours` 上，不计算任何 `expires_at`——到期时间属于登记报价时（07 票）的计算。
- 判重：以去空白后的来源链接精确匹配，先 `findBySourceUrl` 判重返回 409 `PLATFORM_EXISTS`；`platform` 的 `uk_platform_source_url` 保留为最终兜底，`DuplicateKeyException` 同样转 409。重复登记不覆盖原记录，名称与有效期保持首次登记值（用例核对行数、编号、名称与有效期）。

### 已知边界（审查确认后不采纳或后续票处理）

- 门禁在 handler 内执行，`@RequestBody` 的解析由框架在方法调用前完成：匿名的畸形 JSON 请求会先得到框架级 400/415，而不是 401。正常请求体下 401/403 一律先于校验与写库。若要覆盖畸形体，需把管理员门禁上移到过滤器/拦截器，会改变 02 票已定的入口契约，未在本票展开。
- 判重按来源链接精确字符串比较（与数据库唯一约束同口径），不做尾斜杠、主机大小写或协议归一化：规格只要求「来源链接唯一」，归一化会改变等价类，属自定项，留待复核。
- 唯一约束兜底在 `@Transactional` 内捕获 `DuplicateKeyException`：H2（本项目数据库）下语句级失败不中止事务，能正常返回 409；若换用会在语句失败后中止事务的数据库，该分支需改为独立事务。并发登记同一来源链接的竞态无稳定用例，靠约束兜底。
- 未采纳的审查建议：① controller 的 `try/catch` + `failure(BizException)` 已是第 4 份同形拷贝，与 01、02 及推荐分支一致，留待全局异常处理器票统一；② `trimToNull`／`invalidInput` 与 `AccountService`、`OfferQueryService` 同形，抽出会新增比重复更大的共享面；③ 测试内 `login`／`extractSessionId` 辅助与 `AdminCollectionRunAccessTest` 同形，抽公共夹具属独立改动；④ 不为「来源链接」与「报价有效期」补术语——`GLOSSARY.md` 第 37、39 行已有这两条。
- 环境说明：实现与验收都在独立工作树 `D:\Code\ComputeNexus-wt\compute-offers-03`（从 `main@354568a` 新建）进行，未影响原仓库中并行会话的未提交改动。

## TDD 证据

1. 基线：开工前在工作树运行 `mvn -B -o clean verify`，**62 个测试通过、0 失败、0 错误**；Flyway 校验 7 个迁移（含 V6 建 `platform` 表），未新增迁移。
2. 首轮红灯：先写 `PlatformRegistrationTest`（真实内嵌容器 + 真实 H2 + Flyway，`RANDOM_PORT`；身份一律经 foundation/06 的 `FoundationSeedService.load` 写入演示账号，密码运行时随机生成，再用 `POST /api/v1/auth/login` 取得真实会话 Cookie），运行 `mvn -B -o test -Dtest=PlatformRegistrationTest`：`Tests run: 7, Failures: 7, Errors: 0`，七处断言的实际值均为 **404**——入口尚未建立，红灯落在验收行为上而非测试自身。
3. 绿灯：补 `ErrorCode` 两个常量、`Platform`、`PlatformRepository`、`PlatformRegistrationRequest`／`Response`、`PlatformRegistrationService`、`AdminPlatformController` 后，同一命令 7/7 通过。
4. code-review 双轴审查本票 8 个文件：
   - Standards 轴采纳 3 处：① `INVALID_SOURCE` 的注释原写「该码随后续入口共用」，与 `ErrorCode` 中「不同功能的错误码各自独立声明」的既有约定冲突，改为「同一功能规格第 4 节内复用、不跨功能复用」；② `requireCompliantSource` 更名为 `requireCompliantSourceUrl`，与 `requireName`／`requireQuoteValidityHours` 一样点明被校验的字段；③ `DEFAULT_QUOTE_VALIDITY_HOURS` 收紧为 `private`，当前无外部引用。
   - Standards 轴误报 1 处：「新增术语未进术语表」——`GLOSSARY.md` 第 37 行「来源链接」、第 39 行「报价有效期」本已存在。
   - Standards 轴判断题不采纳 4 处（controller 第 4 份 `failure` 拷贝、`trimToNull` 第三份、测试助手重复、`register` 承载解析/判重/映射）：与仓库既有写法一致，02 票已有同样结论并留给全局异常处理器票，理由记入「已知边界」。
   - Spec 轴核查通过项：未登录 401、成员与负责人 403 且不写库；成功登记回显编号与生效有效期；默认 24 小时落库；重复来源 409 且库内只有原记录、名称与有效期未被覆盖；不合规来源 422 且不写库；未新增迁移、复用 V6 `platform` 表；并行分支的 `DEMAND_*` 与 `ADMIN_*` 错误码保留。
   - Spec 轴提示项：响应多带 `name`／`sourceUrl`（规格只要求编号与有效期，属核对用途，无害）；名称缺失与有效期非正的 400 分支未列入接口表（符合复核清单「输入用 400」的通用约定）；来源链接不做归一化、畸形 JSON 不走 401——均已写入「已知边界」。
5. 修复后复跑：本票 `Tests run: 7, Failures: 0, Errors: 0`（新增 1 条「门禁先于入参校验」断言并入成员用例）；全量 `mvn -B -o clean verify` **69 个测试通过、0 失败、0 错误**（原 62 + 新增 7），注册、登录、权限、种子、公开方案与推荐相关用例全部保持通过。
