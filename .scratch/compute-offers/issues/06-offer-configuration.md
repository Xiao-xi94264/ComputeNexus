# 06 维护算力租赁方案配置

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/01, compute-offers/03, compute-offers/04

## 目标

管理员维护已核对来源的配置，公开查询能显示方案及其待核验报价状态。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

算力租赁方案维护、公开查询、验收。

## 验收标准

- [x] 调用算力租赁方案管理接口可保存第三方平台、GPU 型号、卡数、配套配置和来源链接。
- [x] 首次录入且尚无核验报价时，一次公开详情查询显示已核对配置与待核验报价，不展示未经核验的价格。

## Answer

实现提交：`5ed2fae`（compute-offers-06: 实现管理员维护算力租赁方案配置）。

### 基线说明

开票时 `main@354568a` 只含 foundation/06 与 compute-offers/01、02、04；compute-offers/03 的实现提交 `6c56123` 仍在分支上。经确认后，在本工作树从 `3db9b08`（当时的 main）新建分支，本地合入 compute-offers-03（基线提交 `cf05d7f`），并去重合并后重复的 `ErrorCode.INVALID_SOURCE`（基线提交 `64c8253`）。主仓与其他工作树未被改动。

### 实际接口

| 方法 | 路径 | 入参 | 成功返回 | 业务错误 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/admin/offers` | `platformId`、`gpuModelId`、`gpuCount`、`configuration`、`sourceUrl`、可选 `rentalEntryUrl` | 201，方案编号、平台与型号、卡数、配置、来源、入口地址与入口状态 | 400 `INVALID_INPUT`、401 `AUTH_REQUIRED`、403 `FORBIDDEN`、404 `PLATFORM_NOT_FOUND` / `GPU_MODEL_NOT_FOUND`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |
| PUT | `/api/v1/admin/offers/{offerId}` | 同上 | 200，同上 | 400 `INVALID_INPUT`、401、403、404 `OFFER_NOT_FOUND` / `PLATFORM_NOT_FOUND` / `GPU_MODEL_NOT_FOUND`、409 `DUPLICATE_RECORD`、422 `INVALID_SOURCE` |

- 复用 `AdminAccessGuard`（401/403 符号码）、`Result`、`SourceLinkValidator`、`PlatformRepository`、`GpuModelRepository` 与 V6 的 `offer` 表；未新增迁移，未引入 Lombok 或新依赖。
- 新建入口状态固定 `UNCONFIRMED`（规格 2.3）。
- 更新保留原入口状态；仅当原状态为 `CONFIRMED_AVAILABLE` 且入口地址与库内值不同才回落 `UNCONFIRMED`（规格 2.3、第 4 节）。`CONFIRMED_INVALID` 与 `UNCONFIRMED` 不因地址变化改状态。
- 重复按 V6 组合唯一约束 `(platform_id, source_url, gpu_model_id, gpu_count, configuration)` 判定，撞约束转 409，不在应用内先查后写。
- 存在性判定顺序：入参（400/422）→ 方案（PUT）→ 平台 → 型号；PUT 的目标方案不存在时始终返回 `OFFER_NOT_FOUND`。
- `configuration` 去首尾空白后写入，长度上限 500 与列宽一致。

### 验收证据

1. 管理接口保存配置：`POST /api/v1/admin/offers` 返回 201；库内 `offer` 行的 `platform_id`、`gpu_model_id`、`gpu_count`、`configuration`、`source_url`、`rental_entry_url`、`entry_status` 与请求一致。
2. 首次录入的公开详情：匿名 `GET /api/v1/offers/{id}` 返回 200，可见平台名、型号、卡数、配套配置、来源链接与 `entryStatus=UNCONFIRMED`；`latestQuote.status=PENDING_VERIFICATION`，响应不含 `currency`、`unitPrice`、`fixedFee`、`billingQuantity`、`mandatoryFee`、`verifiedAt`、`expiresAt`、`sourceUrl`，也不含 `rentalEntryUrl`。

### 已知边界（复核后保留）

- 入口地址按「未提供可空、提供即校验」处理：V6 的 `rental_entry_url` 可空，CSV 导入与自动采集可能先建无入口的方案；公开响应与跳转入口本就按状态屏蔽地址。
- 地址变更判定用字符串全等，协议/主机大小写或尾斜杠差异也算变更，事件上更保守（需重新核对）。
- 报价登记（07）与入口状态确认（13）未实现：本票不写 `reference_quote`，不提供 `entry-status` 入口。

## TDD 证据

1. 基线：工作树 `mvn -B clean verify`，**80 个测试通过、0 失败**（62 基础 + 03 的 7 + 04 的 11）。
2. 红灯：先写 `OfferConfigurationTest`（真实内嵌容器 + 真实 H2 + Flyway，`RANDOM_PORT`；平台与 GPU 型号均经真实管理接口建立，身份经 foundation/06 种子与真实登录会话）。运行 `mvn -B test -Dtest=OfferConfigurationTest`：`Tests run: 10, Failures: 10, Errors: 0`，断言全部落在 `expected: 201/401/400/422/404 but was: 404`——入口尚未建立。
3. 绿灯：补 `ErrorCode.PLATFORM_NOT_FOUND`、`OfferConfiguration`、请求/响应 DTO、`OfferConfigurationRepository`、`GpuModelRepository.findById`、`OfferConfigurationService`、`AdminOfferController` 后，同一命令 10/10 通过。
4. code-review 双轴（Standards / Spec）审查本票 9 个文件，采纳的修复：
   - 入口地址由必填改为可空（与 V6 可空列及后续导入路径一致），补「省略入口仍可登记」用例；
   - 入口状态回落移入 `OfferConfiguration.entryStatusAfterEntryUrlChange`，消除 Feature Envy；
   - 响应改由 `OfferConfigurationResponse.of` 组装，与 `GpuModelResponse.of` 一致；
   - `PLATFORM_NOT_FOUND` 归入平台错误码段；`GpuModelRepository` 类注释改为读写仓储；
   - 补更新侧用例：组合冲突 409 且两条记录保持原值、来源不合规 422 且原记录不变、方案与平台同时不存在时返回 `OFFER_NOT_FOUND`。
   未采纳：编号解析与文本校验的第三份副本（03/04 已记录留待统一异常处理票）、控制器 `failure` 同形（既有约定）、类名 `OfferConfiguration` 与字段 `configuration` 的区分（沿用票面与词汇表用词）。
5. 修复后复测：`mvn -B test -Dtest=OfferConfigurationTest` **13/13**；`mvn -B clean verify` **93 个测试通过、0 失败、0 错误**（80 基线 + 13 本票）。
