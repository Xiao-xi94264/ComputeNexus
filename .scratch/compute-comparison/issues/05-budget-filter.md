# 05 按币种筛选预算内方案

Type: task
Status: resolved
Blocked by: foundation/06, compute-comparison/03

## 目标

用用户本次输入的预算筛选可比较的有效方案。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

预算筛选、对比结果、验收。

## 验收标准

- [x] 同币种且总费用完整的有效方案，响应按预算金额准确判断是否符合。
- [x] 缺费、过期或币种不同的方案没有符合预算的标记。

## Answer

实现提交：`0434a57`（实现按币种筛选预算内方案）、`d49199e`（审查修复：恢复对比条目组装提取、币种精确相等）。票文件提交见本提交哈希。

部署步骤：本票分支 `compute-comparison-05`（基于 `6147433` = 集成基线，即 3-3 及上一组已通过全量测试的提交），合并后按既有 Spring Boot 方式部署，无新增迁移。

实现说明：

- 复用既有 `POST /api/v1/offer-comparisons`（`OfferComparisonController` 不变），`OfferComparisonRequest` 新增可选 `budgetAmount`（预算金额）与 `budgetCurrency`（币种），费用结果复用 `CostEstimateService`（01、02 票口径）；响应 `OfferComparisonItem` 末尾新增 `withinBudget`（预算符合），3-3 原字段名与顺序不变。
- 预算判断口径（本次确认）：只比较同币种、有效报价且预计总费用完整（`estimatedTotalCost` 非空）的方案；小于或等于预算标记符合（`true`），超过预算标记不符合（`false`，用户确认「准确判断是否符合」）；缺费、待核验、历史报价或币种不同的方案保留原展示并省略标记。
- 入参校验（已确认口径）：预算金额与币种必须成对出现、金额大于 0、币种非空白，否则整单 400 INVALID_INPUT；校验先于编号去重。
- 币种比较按规格「同币种」取去除首尾空白后的精确相等，不做大小写归一、不做汇率换算、不读取团队预算（审查修复 `d49199e` 由 `equalsIgnoreCase` 收紧为精确相等）。
- 配套要求 UNDETERMINED 不影响预算筛选资格（用户确认：预算筛选只看币种与费用完整性，与 3-3「不计达标也不计不达标」一致）。
- 自定口径备注：预算入参金额不限定 2 位小数（规格复核清单的「金额保留 2 位」约束输出金额，合计仍按 01 票在最终合计后四舍五入一次）；预算非法与编号非法并存时错误码取先校验的预算错误（规格未定义优先级）。
- 新术语「预算金额」「预算符合」已按词汇表规则补录 GLOSSARY.md（基线中尚无「预算金额」词条，随本票补入）。
- 与 3-4（价格排名）并行：本票不输出价格名次，排名由 04 票在同一响应上扩展。

## TDD 证据

红灯（预算字段与校验未实现，5 用例中 4 失败；缺费用例期望值 97.70 修正后为最终版本）：

```
mvn test -Dtest=BudgetFilterTest
[ERROR]   BudgetFilterTest.budgetBoundariesMarkUnderEqualAndOver:113 [小于预算应标记符合]
Expecting value to be true but was false
[ERROR]   BudgetFilterTest.ineligibleOffersKeepOriginalViewWithoutBudgetMarker:154
expected: 98.00 but was: 97.7
[ERROR]   BudgetFilterTest.invalidBudgetInputIsRejected:213 expected: 400 but was: 200
[ERROR]   BudgetFilterTest.undeterminedRequirementsDoNotAffectBudgetMarker:196
[UNDETERMINED 不影响预算标记] Expecting value to be true but was false
Tests run: 5, Failures: 4, Errors: 0, Skipped: 0
```

绿灯（实现后 5/5 通过）：

```
mvn test -Dtest=BudgetFilterTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.computenexus.comparison.BudgetFilterTest
```

全量（审查修复 `d49199e` 后复测）：

```
mvn clean verify
[INFO] Tests run: 239, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

验收用例（真实内嵌容器 + H2 + Flyway，匿名 HTTP，无会话 Cookie）：

- 预算 100.00 CNY，三条同币种报价齐全方案（99.70 / 100.00 / 100.30）：`withinBudget` 分别 true / true / false；响应字段顺序保持 3-3 原序且 `withinBudget` 追加在 cost 之后。
- 缺费（已知费用 97.70 与待确认项「必收项」）、历史报价（HISTORICAL）、待核验（无报价，PENDING_VERIFICATION）、异币种（HKD）：四个方案均保留原费用展示且响应不含 `withinBudget`。
- 同时提出配套最低要求与预算：匹配结果仍 UNDETERMINED 且 `withinBudget=true`。
- 预算金额 0、-5、只给金额、只给币种、空白币种：均 400 INVALID_INPUT。
- 不提供预算：与 3-3 行为一致，费用齐全方案也不含 `withinBudget`。

code-review 双轴审查（基准 `6147433`）：Standards 轴 1 项硬违规（票文件未随实现提交，由本票文件提交解决）与判断题若干（测试建数重复沿用「每测试类自包含」既有约定豁免、预算金额+币种成对传递不引入新类型）；Spec 轴无缺失项，2 项判断题已处理或落票备注（币种精确相等已修复、预算入参不限 2 位已备注）。
