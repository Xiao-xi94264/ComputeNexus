# 13 确认、停用和恢复官方租赁入口

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/06

## 目标

管理员单独核对和维护官方租赁入口的状态。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

官方租赁入口维护、状态校验、验收。

## 验收标准

- [x] 通过入口状态接口可将已核对的链接设为可用或失效，变更链接地址后回到待确认。
- [x] 更新入口状态后查询参考报价，其核验时间和到期时间保持原值。

## Answer

实现 `PUT /api/v1/admin/offers/{id}/entry-status`，复用 2-6 的入口字段、`OfferEntryStatus` 状态与管理员的 `AdminAccessGuard` 门禁，新增 `INVALID_TRANSITION`（409）错误码与 `OfferConfigurationRepository.updateEntry`（只写 `rental_entry_url`、`entry_status` 两列）。

- **确认可用 / 核实失效 / 失效后恢复**：按 `OfferEntryStatus.canTransitionTo` 允许的四条流转写入（尚未确认可用、已确认失效 → 已确认可用；尚未确认可用、已确认可用 → 已确认失效）；未列为允许的流转（含同状态重复提交）一律 409 `INVALID_TRANSITION` 且原状态保留。
- **地址变更回落**：已确认可用的入口更换地址后回到「尚未确认可用」（`OfferConfiguration.entryStatusAfterEntryUrlChange`），地址变更优先于本次请求的状态；尚未确认可用、已确认失效换地址保留原状态。尚未确认可用的入口补入首个地址不属于「变更已核对地址」，可一步确认。
- **公开详情暴露规则**：`OfferQueryService` 只在入口已确认可用时在公开详情里返回 `rentalEntryUrl`，其余状态只返回状态本身（沿用既有实现，本票以测试固化）。
- **入口维护只更新相关字段**：`UPDATE_ENTRY` 只改入口状态与入口地址两列，平台、型号、卡数、配套配置、来源链接与参考报价均不受影响。
- **来源链接只校验不落库**：请求的 `sourceUrl` 作为本次核对凭据，经 `SourceLinkValidator` 校验（422 `INVALID_SOURCE`），不写入 `offer.source_url`。
- **入口地址可省略**：省略时沿用库内地址只改状态；确认可用时库内与请求均无地址则 422 `INVALID_SOURCE`，核实失效不要求地址。

实现提交短哈希：`ebe1a02`（9 文件，+965/-12）。

## TDD 证据

- **红灯**：先写 `OfferEntryStatusTest`（14 个用例），在接口尚未建立时运行，全部失败（编译不过/404），确认红灯。
- **绿灯**：实现服务、DTO、错误码与控制器映射后，`mvn -B test -Dtest=OfferEntryStatusTest` 14/14 通过。
- **全量回归**：`mvn clean verify` BUILD SUCCESS，163 个测试全绿（149 基线 + 14 本票）。

验收覆盖（对应测试类 `OfferEntryStatusTest`）：

1. 确认可用 + 公开详情暴露入口地址 — `adminConfirmsEntryAvailableAndPublicDetailExposesEntryUrl`
2. 核实失效 + 公开详情只返回状态 — `adminConfirmsEntryInvalidAndPublicDetailOnlyShowsStatus`
3. 失效后恢复 — `invalidEntryCanBeConfirmedAvailableAgain`
4. 变更地址回落待确认并可再次确认 — `changedEntryUrlReturnsToUnconfirmedThenReconfirm`
5. 地址变更优先于请求状态 — `confirmedEntryAddressChangeSupersedesRequestedStatus`
6. 尚未确认可用补入地址可一步确认/核实失效 — `unconfirmedEntryAppliesRequestedStatusTogetherWithNewAddress`、`firstEntryUrlCanBeConfirmedInOneCall`
7. 非法流转被拒绝且原状态保留 — `transitionsNotListedBySpecAreRejectedAndKeepOriginalState`
8. 报价核验/到期时间不变（含来源链接不落库）— `entryMaintenanceKeepsQuoteVerificationAndExpiryTimes`
9. 匿名/非管理员 401/403 — `anonymousAndNonAdminCannotUpdateEntryStatus`
10. 404、400/422 入参校验 — `unknownOfferReturnsNotFoundWithoutWriting`、`invalidStatusOrOfferIdIsRejectedAsBadRequest`、`invalidSourceOrEntryUrlIsRejectedWithoutWriting`、`confirmingEntryWithoutAnyAddressIsRejected`
