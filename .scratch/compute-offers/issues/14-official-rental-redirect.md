# 14 从可用入口跳转到第三方

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/13, compute-offers/08

## 目标

向用户提供可用的官方租赁跳转入口。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

官方入口跳转、公开展示、验收。

## 验收标准

- [x] 可用入口的 HTTP 请求返回 302 和第三方地址，待确认或失效入口返回 ENTRY_UNAVAILABLE。
- [x] 当报价已成为历史报价而入口仍可用时，跳转请求仍可返回第三方地址。

## Answer

实现 `GET /api/v1/offers/{id}/rental-entry`（公开，无需登录），复用 13 票保存并确认的官方租赁入口与 07/08 票的参考报价时效体系。

- **302 跳转**：入口为 `CONFIRMED_AVAILABLE` 时返回 HTTP 302，`Location` 为入口状态维护保存的第三方地址，正文为空；跳转是纯读取，方案、入口状态与报价记录保持原值。
- **409 ENTRY_UNAVAILABLE**：入口尚未确认可用或已确认失效时返回，新增错误码 `ENTRY_UNAVAILABLE`（409）；拒绝时不发出第三方跳转，也不改变任何记录。
- **404 OFFER_NOT_FOUND**：方案不存在返回；编号非法（非正整数）沿用公开查询惯例返回 400 `INVALID_INPUT`。
- **入口与报价分别判断**（规格 2.3）：跳转只看入口状态，报价成为历史报价（含方案无报价）不影响跳转。
- **防御口径**：入口维护保证已确认可用必有地址，库内地址缺失的脏数据同样按 `ENTRY_UNAVAILABLE` 拒绝，不发出无地址跳转。
- **错误返回体**：跳转入口的业务失败沿用仓库统一 `Result` 结构（code + message），与同控制器其他查询一致。

前置基线：本票分支基于 `codex/compute-offers-08`（含 foundation/06 的 `6193871`、compute-offers/07 的 `c7bec63`、08 的 `3a1fe1a`/`a8892c0`），并入 compute-offers/13 的 `ebe1a02`（合并提交 `4c64e16`）。部署沿用现有 Flyway 迁移，无新增表结构。

实现提交短哈希：`3c04c59`（4 文件，+469）。审查修复（常量提取、复用统一失败路径）已包含在该提交中。

## TDD 证据

- **红灯**：先写 `RentalEntryRedirectTest`（4 个用例）再实现。定向运行 4/4 失败：已确认入口期望 302 实际 404，未确认入口期望 409 实际 404，未知方案期望 `OFFER_NOT_FOUND` 实际容器默认错误页，确认红灯。
- **绿灯**：实现 `ErrorCode.ENTRY_UNAVAILABLE`、`OfferQueryService.resolveRentalEntryUrl` 与 `OfferController` 跳转映射后，`mvn test -Dtest=RentalEntryRedirectTest` 4/4 通过。
- **全量回归**：审查修复后 `mvn clean verify` BUILD SUCCESS，181 项测试全绿（177 基线 + 4 本票），失败、错误、跳过均为 0。

验收覆盖（对应测试类 `RentalEntryRedirectTest`）：

1. 已确认入口返回 302 与第三方地址，HTTP 客户端显式 `Redirect.NEVER` 直接读取状态码与 Location，正文为空；跳转前后方案行与报价行逐列快照相等，公开详情入口开放、报价仍 VALID — `confirmedEntryRedirectsToSavedThirdPartyUrl`
2. 尚未确认可用与已确认失效均返回 409 `ENTRY_UNAVAILABLE`，两种拒绝都不改变方案行 — `unconfirmedOrInvalidatedEntryReturnsEntryUnavailable`
3. 用 08 票 `@MockBean` 可控时钟把报价推进到历史状态（核验时刻早于当前 26 小时，默认 24 小时有效期已过），公开详情显示 HISTORICAL 而入口仍可用，跳转仍返回 302 与第三方地址，报价行的核验时间、到期时间、金额保持原值 — `historicalQuoteWithAvailableEntryStillRedirects`
4. 未知方案 404 `OFFER_NOT_FOUND`，非法编号（`abc`、`0`）400 `INVALID_INPUT` — `unknownOrInvalidOfferIdReturnsExpectedError`
