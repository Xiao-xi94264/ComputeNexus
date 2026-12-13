# 04 在可比范围内按预计总费用排名

Type: task
Status: resolved
Blocked by: foundation/06, compute-comparison/03

## 目标

只在同型号、同卡数、同币种的完整有效报价之间排名。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

分组排名、对比展示、验收。

## 验收标准

- [x] 同组报价按预计总费用从低到高排列，同价时以方案编号稳定排序。
- [x] 卡数或币种不同的方案分组展示，缺费或历史报价没有默认价格名次。

## Answer

实现提交：`0c0fb3e`（在可比范围内按预计总费用实现分组价格排名）、`02e7a41`（审查修复：补录排名术语、显式校验有效报价并改用组合分组键）。票文件提交见本提交哈希。

部署步骤：本票分支 `compute-comparison-04`（基于集成基线 `6147433`），合并后按既有 Spring Boot 方式部署，无新增迁移。

实现说明：

- 在既有公开 `POST /api/v1/offer-comparisons` 响应上扩展 `priceRankings` 字段：每个可比范围组含 `gpuModelName`、`gpuCount`、`currency` 与 `entries`（方案编号 + 预计总费用）。分组复用 3-3 的对比条目与现有 `CostEstimateService` 估算结果，按 GPU 型号、卡数、币种划分组；组内按预计总费用升序，同价按方案编号升序稳定排序（规格第 5 节）。
- 排名资格口径：只有报价状态有效且预计总费用完整的方案参与（显式校验 `quoteStatus == VALID` 与 `estimatedTotalCost != null`，不依赖「非有效报价必无预计总费用」的隐式耦合）；缺费、待核验报价、历史报价保留在 `offers` 列表原顺序原展示，不获默认名次（ADR 0008、0010）。
- 组间顺序为自定口径：按方案在对比列表中的首次出现顺序，保持响应稳定可复现。
- 配套要求口径（经用户确认）：请求携带 `requiredConditions` 且匹配结果为 `UNDETERMINED`（3-3 口径）的方案仍参与默认排名——「无法判定」不计达标也不计不达标（GLOSSARY「无法判定」定义），配套要求原样并排展示；后续若用户提出必选配套要求且需影响排名资格，再按场景补票。
- 预算筛选留给 05 票，本票不输出预算字段。
- 审查修复补录 GLOSSARY.md 术语：价格排名、可比范围、缺费（基线术语表缺 offers 域词条；主仓工作区另有未提交的完整术语表，不在本票范围）。

## TDD 证据

红灯（排名未实现，5/5 失败，均为响应缺 `priceRankings`）：

```
mvn test -Dtest=GroupedPriceRankingTest
[ERROR] GroupedPriceRankingTest.sameGroupRanksCheapestFirst:118->soleGroup:276 [priceRankings 应存在且只有一个可比范围组] Expected size: 1 but was: 0
[ERROR] GroupedPriceRankingTest.equalTotalsTieBreakByOfferIdAscending:145->soleGroup:276 Expected size: 1 but was: 0
[ERROR] GroupedPriceRankingTest.groupsByModelCountAndCurrency:178 Expected size: 4 but was: 0
[ERROR] GroupedPriceRankingTest.incompleteOffersStayVisibleWithoutRank:227->soleGroup:276 Expected size: 1 but was: 0
[ERROR] GroupedPriceRankingTest.undeterminedRequirementsDoNotBlockRanking:262->soleGroup:276 Expected size: 1 but was: 0
Tests run: 5, Failures: 5, Errors: 0, Skipped: 0
```

绿灯（实现后 5/5 通过）：

```
mvn test -Dtest=GroupedPriceRankingTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.computenexus.comparison.GroupedPriceRankingTest
```

全量（审查修复后复测）：

```
mvn clean verify
[INFO] Tests run: 239, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

验收用例（真实内嵌容器 + H2 + Flyway，匿名 HTTP，固定时钟）：

- 同组低价优先：同型号（A100）、同卡数 8、同币种 CNY 三条有效报价，预计总费用 410.00 / 100.00 / 255.00 → 排名条目按 100.00 → 255.00 → 410.00，方案保持请求顺序。
- 同价稳定排序：两条报价预计总费用均为 165.00（请求故意把后建编号放前）→ 条目按方案编号升序。
- 分组：同请求混入型号不同（A100/H800）、卡数不同（8/4）、币种不同（CNY/USD）的方案 → 4 个可比范围组，组内各自升序，组间按首次出现顺序。
- 缺费、历史报价、无报价不获名次：缺必收项（已知费用 80.00 + 待确认项「必收项」）、历史报价（HISTORICAL + 「有效报价」）、无报价（PENDING_VERIFICATION + 「有效报价」）均保留在对比列表原位置展示，排名组只含费用完整的有效方案。
- UNDETERMINED 不影响排名（已确认口径）：带 `minMemory` 要求的请求仍返回排名，匹配结果 `UNDETERMINED`。

code-review 双轴审查（基准 `6147433`）：Standards 轴 1 项硬违规（GLOSSARY 未补录新术语，已修复）与 4 项判断题（分组键改 record、消除重复求值已顺手修复；注释重复与 Feature Envy 判断题按现状保留）；Spec 轴无缺失、无 scope creep，1 项建议（显式校验 `quoteStatus == VALID`）已采纳。
