# 10 逐条导入 CSV 方案及报价

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/09

## 目标

批量录入算力租赁方案和参考报价，并返回逐行处理结果。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

CSV 导入、方案和报价入库、验收。

## 验收标准

- [x] 同批提交有效、重复及不合规的记录，HTTP 回执分别显示已登记、原样重复及拒绝原因。
- [x] 超过 100 条数据行时返回 BATCH_TOO_LARGE，数据库未写入这批记录。

## Answer

实现提交：`8c81317`（实现）、`bc12eb7`（审查修复）。分支 `codex/compute-offers-10`，基于集成基线 `739e3d8`（foundation/06 的 c24f1f3 与 compute-offers/09 的 38aa43b 均已确认在该基线内）。

部署步骤：无新增迁移、无配置变更；合入后随应用启动即生效，接口为 `POST /api/v1/admin/offer-imports`（`text/csv` 请求体，UTF-8）。

实现要点：

- 行格式：固定表头 `platformId,gpuModelId,gpuCount,configuration,offerSourceUrl,rentalEntryUrl,quoteSourceUrl,verifiedAt,currency,billingMode,unitPrice,fixedFee,billingQuantity,mandatoryFee`（规格未定义，经确认按「自定，待复核」登记）。
- 一行按方案组合唯一约束（平台+来源链接+GPU 型号+卡数+配套配置，规格第 3 节）匹配既有方案：命中复用该方案登记报价，未命中新建方案（入口状态=尚未确认可用）；组合相同而来源链接不同算新方案，允许并存（经确认口径）。
- 报价登记复用 `ReferenceQuoteRegistrationService`：来源校验、「方案+核验时间」去重、按核验时间加平台有效期计算到期时间。
- 每行一个独立事务（`CsvOfferImportRowProcessor`）：失败行整体回滚、零部分写入，其余行继续；批内重复按行序逐条应用规格第 3 节规则。
- 行数核对先于任何写入：超过 100 条返回 `BATCH_TOO_LARGE`，整批零写入；恰好 100 条正常登记。
- 新增错误码 `INVALID_CSV`、`BATCH_TOO_LARGE`（均 400）。

验收证据（全部通过独立 SQL 回查验证）：

- 混合批次 6 行：已登记、批内原样重复（同 quoteId）、库内原样重复（既有 offerId/quoteId）、已登记、同核验时间不同内容拒绝（QUOTE_CONFLICT）、核验时间格式非法拒绝（INVALID_QUOTE）；冲突行未覆盖首登记报价，拒绝行方案组合零写入，全库方案 3 条、报价 3 条。
- 100 条边界：逐行 REGISTERED，库内方案与报价各 100 条。
- 101 条：返回 400 `BATCH_TOO_LARGE`，方案与报价表零写入。
- 非管理员：未登录 401 `AUTH_REQUIRED`，普通成员与团队负责人 403 `FORBIDDEN`，门禁先于 CSV 解析（格式错误的 CSV 同样先按 403 拒绝）。
- 到期时间：平台有效期 6 小时、模拟导入时刻为核验时间后 2 小时，库内 `EXPIRES_AT = 核验时间 + 6 小时`，与导入时刻无关。
- UTF-8：客户端省略 charset 时中文配置列仍按 UTF-8 正确落库。
- 全量回归：`mvn clean verify` 202 个测试全部通过（BUILD SUCCESS）。

## TDD 证据

1. 红灯（2026-12-12）：先写 `CsvOfferImportTest` 6 个验收用例再实现，运行结果 `Tests run: 6, Failures: 6`——全部因 `POST /api/v1/admin/offer-imports` 未实现返回 404 失败。
2. 中间修复：组合查询误拼 `SELECT_OFFER` 尾部 WHERE 导致参数缺失（500），抽出 `SELECT_OFFER_COLUMNS` 与 `mapOffer` 后修正。
3. 绿灯（8c81317）：`Tests run: 6, Failures: 0`；随后全量 `mvn clean verify` 201 个测试全部通过。
4. 审查修复（bc12eb7）：code-review 两轴审查后修复 UTF-8 固定解码、引号闭合后缀判 `INVALID_CSV`，并合并 `OfferConfigurationService` 的 validate/validated 双层方法；新增 UTF-8 无 charset 用例与引号后缀用例，`Tests run: 7, Failures: 0`，全量复测 202 个测试全部通过（BUILD SUCCESS）。

## Comments

- 规格未定义的四处口径经与需求方确认（2026-12-12）：①行内方案按组合唯一约束匹配，未命中新建；②组合相同来源链接不同算新方案；③`text/csv` + 固定表头列格式；④批内重复按行序逐条应用规格第 3 节规则。前三项属规格第 5 节「自定，待复核」范围。
- 遗留观察：「原样重复」在规格第 4 节使用但未收录进 `GLOSSARY.md`，属规格侧术语维护，未在本票路径内改动。
- 审查轴判断项维持现状：回执 `status` 用字符串与仓库既有 `"VALID"/"HISTORICAL"` 风格一致；`requirePlatform/requireGpuModel` 与方案维护服务重复有注释说明的取舍（保业务错误码）。
- 错误 Content-Type 的请求在进入控制器前由 Spring 返回 415，不经过 401/403 门禁，属框架内容协商行为，票面未要求，未处理。
