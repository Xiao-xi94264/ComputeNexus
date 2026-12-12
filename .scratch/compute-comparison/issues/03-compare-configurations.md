# 03 按条件并排对比方案

Type: task
Status: resolved
Blocked by: foundation/06, compute-comparison/02

## 目标

在一次对比中展示去重后的方案和配套条件。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

对比接口、配置筛选和展示、验收。

## 验收标准

- [x] 一次对比请求可查看各方案配置及是否满足用户明确的配套要求，同一编号不重复展示。
- [x] 超过规格规定的 20 条方案时，对比 HTTP 请求返回 INVALID_INPUT。

## Answer

实现提交：`d1d8de5`（实现公开方案对比并去重展示配置与费用结果）、`0ede36c`（审查修复：补录对比术语、对齐错误助手约定、统一匹配结果省略口径）。票文件提交见本提交哈希。

部署步骤：本票分支 `compute-comparison-03`（基于 `3ca39be` = 集成基线 `739e3d8` + 02 票验收测试），合并后按既有 Spring Boot 方式部署，无新增迁移。

实现说明：

- 新增公开 `POST /api/v1/offer-comparisons`（`OfferComparisonController`、`OfferComparisonService`，DTO：`OfferComparisonRequest/Response/Item/RequirementMatchView`）。请求先检查方案编号至多 20 条再按编号去重，保持首次出现顺序；费用结果复用 01、02 票的 `CostEstimateService`（预计总费用或已知费用与待确认项），官方入口仅已确认可用时返回地址。价格排名与预算字段留给 04、05 票。
- 配套要求匹配口径（本次确认）：`offer.configuration` 为自由文本（库内实测「4 卡 H100，48 vCPU，768GB 内存」「AMD EPYC 7B13 64 vCPU / 512GB / 2TB NVMe」「2 x 32 vCPU / 256GB」三种写法并存，无结构化配套参数列），按用户确认不解析自由文本，每项 CPU/内存/存储最低要求的匹配结果一律 `UNDETERMINED`（无法判定），不计达标也不计不达标，要求原文回显。新术语已补录 GLOSSARY.md（方案对比、无法判定）。
- 自定口径备注：空编号列表返回 400 INVALID_INPUT（规格仅规定超限与非法编号，空对比无结果可展示，按非法输入处理）；21 个原始编号即使含重复也超限（用户指示的「先检查数量、再按编号去重」顺序）。
- 已知取舍：每条方案由估算入口与展示各读取一次（复用 01 票估算签名，避免改动已验收代码）；测试内保留字面量 20 作为规格独立来源，不引用服务常量；测试建数助手沿用既有「每测试类自包含」约定。

## TDD 证据

红灯（接口未实现，6/6 失败，均为 404）：

```
mvn test -Dtest=OfferComparisonTest
[ERROR] OfferComparisonTest.comparisonDeduplicatesAndShowsConfigurationCostAndEntry:104 expected: 200 but was: 404
[ERROR] OfferComparisonTest.explicitRequirementsAreReportedAsUndetermined:155 expected: 200 but was: 404
[ERROR] OfferComparisonTest.malformedOfferIdsAndUsageAreRejected:238 [offerIds="abc"] expected: 400 but was: 404
[ERROR] OfferComparisonTest.twentyOffersAreAccepted:191 expected: 200 but was: 404
[ERROR] OfferComparisonTest.twentyOneOfferIdsAreRejectedBeforeDeduplication:213 expected: 400 but was: 404
[ERROR] OfferComparisonTest.unknownOfferIdFailsWholeRequestWith404:229 expected: "OFFER_NOT_FOUND" but was: ""
Tests run: 6, Failures: 6, Errors: 0, Skipped: 0
```

绿灯（实现后 6/6 通过）：

```
mvn test -Dtest=OfferComparisonTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.computenexus.comparison.OfferComparisonTest
```

全量（审查修复后复测）：

```
mvn clean verify
[INFO] Tests run: 212, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

验收用例（真实内嵌容器 + H2 + Flyway，匿名 HTTP，无会话 Cookie）：

- 一次对比含报价齐全、无报价与重复编号 `[A,B,A]`：200，去重后 2 条并保持首次出现顺序；报价齐全方案返回配置原文、预计总费用 410.00（12.50×3×10+30.00+5.00）与已确认可用入口地址；无报价方案返回配置与待确认项「有效报价」。
- 提出 CPU/内存/存储最低要求：每项匹配结果 `UNDETERMINED`（无法判定），要求原文回显，响应不含任何达标标记。
- 恰好 20 条不同编号：200，全部按序返回。
- 21 个原始编号（含重复与未知编号）：400 INVALID_INPUT（先检查数量再去重）。
- 未知方案编号：整单 404 OFFER_NOT_FOUND；非数字、0、-1、空列表：400 INVALID_INPUT；时长 0：400 INVALID_INPUT（沿用 01 票口径）。

code-review 双轴审查（基准 `3ca39be`）：Standards 轴 1 项硬违规（GLOSSARY 未补录新术语，已修复）与 5 项判断题；Spec 轴无重大缺失，2 项自定口径已记录于上。
