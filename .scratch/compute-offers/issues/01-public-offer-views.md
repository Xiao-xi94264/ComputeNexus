# 01 公开查看算力租赁方案

Type: task
Status: resolved
Blocked by: foundation/06

## 目标

公开查看方案列表与详情，从响应查回配置、来源和已核验时间。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

公开方案查询、读取模型、展示、验收。

## 验收标准

- [x] 未登录调用 GET /api/v1/offers，可看到公开方案、配置、报价状态和分页信息。
- [x] 调用 GET /api/v1/offers/{编号}，可查看方案来源链接以及已登记报价的核验时间。

## Answer

实现提交：`cd47fc9`（compute-offers-01: 实现算力租赁方案公开查询）。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| GET | `/api/v1/offers` | 可选 `gpuModel`（GPU 型号名称，精确匹配）、`gpuCount`（卡数）、`page`（从 1 开始，默认 1）、`pageSize`（默认 20，上限 100） | 200，`Result` 包 `{items, page, pageSize, totalItems, totalPages}` | 400 `INVALID_INPUT` |
| GET | `/api/v1/offers/{编号}` | 方案编号 | 200，配置、方案来源链接、入口状态、`latestQuote` | 404 `OFFER_NOT_FOUND`；编号非正整数时 400 `INVALID_INPUT` |

两个接口都不读会话、不判断身份，未登录与已登录得到同一份公开数据。

列表项字段：`offerId`、`platformName`、`gpuModel`、`gpuCount`、`configuration`、`sourceUrl`、`entryStatus`、`quoteStatus`、`quoteVerifiedAt`。
详情在列表字段之外增加 `rentalEntryUrl` 与 `latestQuote{status, verifiedAt, expiresAt, sourceUrl, currency, billingMode, unitPrice, fixedFee, billingQuantity, mandatoryFee}`。

- `quoteStatus` / `latestQuote.status` 取词汇表三态：`PENDING_VERIFICATION`（待核验报价）、`VALID`（有效报价）、`HISTORICAL`（历史报价）。
- `entryStatus` 取 `UNCONFIRMED`、`CONFIRMED_AVAILABLE`、`CONFIRMED_INVALID`；只有 `CONFIRMED_AVAILABLE` 返回 `rentalEntryUrl`，其余两种状态只返回状态。
- 待核验报价只返回 `status`，不返回价格、核验时间、到期时间与报价来源链接。
- 分页与筛选参数一律按字符串接收后自行解析，非法输入返回统一返回体，不落到容器默认错误页。

### 复用的数据结构

- `common`：`Result`、`ErrorCode`、`BizException`、`ClockProvider` 全部沿用，未新增依赖、未引入 Lombok。
- `ErrorCode` 新增两个业务错误码 `INVALID_INPUT`（400）、`OFFER_NOT_FOUND`（404），`code` 用规格第 4 节的符号名；既有通用码（`400`/`401`/`403`/`404`/`409`/`422`）与 `Result` 结构不变，地基测试的断言不受影响。
- 新增迁移 `V6__create_offer_catalog.sql`，按规格第 3 节建四张表：`platform`（第三方平台，含报价有效期小时数）、`gpu_model`（GPU 型号）、`offer`（算力租赁方案，含入口状态与入口地址）、`reference_quote`（参考报价，含核验时间、到期时间与计费明细）。唯一约束按规格：平台与型号的来源链接唯一；方案按「平台 + 来源链接 + 型号 + 卡数 + 配套配置」唯一；报价按「方案 + 核验时间」唯一。V1–V5 未改动。
- 计费明细的固定费用、计费用量、必收项允许为空（未知项保持缺失）；计费方式与计费单价非空，作为能否展示价格的最低要求。后续登记、CSV 导入与有效期配置可直接复用这些列。
- 读取模型：`domain/Offer`（含查询时带出的 `latestQuote`）、`domain/ReferenceQuote`、`OfferEntryStatus`、`QuoteStatus`；`mapper/OfferRepository` 用 `NamedParameterJdbcTemplate` 做联查、筛选与分页，列表/详情各用一条 SQL 取「方案 + 最新报价」，不逐条回查；`dto/PageResponse`、`OfferListItem`、`OfferDetail`、`OfferQuoteView` 只承载公开字段，空字段由 `NON_NULL` 省略。

### 判定口径

- 分页：`page`、`pageSize`、`gpuCount` 必须是大于 0 的整数，`pageSize` 不超过 100，否则 400。页码超过总页数返回 200 空页，因为规格第 5 节的「超出范围」指参数取值边界，不是翻到末页之后。
- 报价状态：读取时用 `ClockProvider.now()` 与库内 `expires_at` 判定，`now` 早于到期时间为有效报价，达到或超过到期时间即为历史报价；核验时间、到期时间都直接读库，不按当前时间重算。
- 列表顺序按方案编号升序，保证翻页稳定。

### 留给后续票

报价登记、报价有效期配置、历史报价列表、302 跳转入口、CSV 导入、自动采集、专业评测与采集记录表均未实现。列表只给报价状态与方案来源链接，不返回入口地址，入口地址只在详情按状态返回。

### 已知边界

- 列表不返回报价到期时间与价格，详情才返回；规格第 6 节演示场景 1 只需列表给出两家的来源链接与配置。
- `verified_at` / `expires_at` 以 `TIMESTAMP` 落库，读写都经同一 JVM 默认时区换算，同一进程内往返一致；跨时区部署需在后续票统一时区口径。
- 错误码字段同时存在符号名（本规格第 4 节点名的）与数字串（地基通用码），客户端应按 HTTP 状态与 `code` 一起判断。

## TDD 证据

1. 先写 `PublicOfferViewsTest`（真实内嵌容器 + 真实 H2 + Flyway，RANDOM_PORT，全部请求不带 Cookie，固定 `ClockProvider` 为 `2026-12-12T00:00:00Z`），运行 `mvn -B -o test -Dtest=PublicOfferViewsTest`：`Tests run: 6, Errors: 6`，全部失败于 `Table "REFERENCE_QUOTE" not found`——迁移尚未建立，红灯。
2. 补 `V6` 迁移、`ErrorCode` 两个错误码、domain/dto/mapper/service/controller 最小实现后，同一命令 6/6 通过；`mvn -B -o clean verify` 47/47 通过（原 41 + 新增 6）。
3. code-review 双轴审查本票 diff：Standards 轴 0 处硬性违规（4 条判断项：controller 失败返回体与既有三处同形、`gpuModel` 命名、读取仓储未走 Spring Data JDBC、枚举名与术语表）；Spec 轴 2 处缺项/偏差（列表缺入口地址、计费明细五列全非空违背「未知项保持缺失」）与 1 处越界（列表多给 `quoteExpiresAt`）。
4. 采纳并修复：
   - 列表移除 `quoteExpiresAt`，只保留报价状态与核验时间；
   - `fixed_fee`、`billing_quantity`、`mandatory_fee` 改为可空，并新增「计费明细未知项不返回」用例；
   - `QuoteStatus.EXPIRED` 更名 `HISTORICAL`，与词汇表「历史报价」一一对应；
   - 分页常量收为私有，重复的编号校验文案提为常量。
5. 未采纳并说明：统一全局异常处理器与统一 controller 失败 helper 属地基范围、改动会越出本票；新增 ADR 非票面要求且 V2–V5 同类结构迁移无先例；列表加入口地址与票据「列表含公开方案、配置、报价状态和分页」的范围不符，入口地址由详情按状态返回。
6. 修复后复跑：本票 `Tests run: 7, Failures: 0, Errors: 0`；全量 `mvn clean verify` 48/48 通过、0 失败、0 错误，注册、登录、权限、种子与迁移测试全部保持通过。
