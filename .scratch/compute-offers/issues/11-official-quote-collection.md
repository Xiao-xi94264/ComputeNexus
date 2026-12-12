# 11 建立自动采集接口并登记成功结果

Type: task
Status: resolved
Blocked by: foundation/06, compute-offers/09

## 目标

把来源可核验的采集结果接入统一报价登记和采集记录，先保留第三方平台接入抽象。

依据[功能规格](../spec.md)和[规格复核清单](../../spec-review.md)。

## 涉及文件范围

自动采集接口、参考报价登记、采集记录、验收。

## 验收标准

- [x] 通过采集接口接收含来源链接、真实核验时间和计费明细的成功结果后，数据库可查到参考报价及对应成功采集记录。
- [x] 管理员查询采集记录时能核对来源与结果。本票的抽象接口验收不替代真实平台联调验收。

## Answer

前置确认：基线 `739e3d8`（集成通过全量测试的提交）已包含 `foundation/06`（种子数据，resolved）与 `compute-offers/09`（平台报价有效期配置，实现提交 `82408ea`）；基线迁移止于 V12，本票新增 V13。

### 实现

- **第三方平台接入抽象**：新增 `ThirdPlatformCollector` 接口，一种平台对应一个适配器实现；内部采集接口只依赖该抽象，不绑定具体平台。本票不选平台、不加外网定时任务，适配器实现由后续接入工作提供。
- **内部采集接口**：`QuoteCollectionService.collect(ThirdPlatformCollector, long offerId)`。顺序固定为方案存在性 → 调用适配器取得 `QuoteCollectionResult`（来源链接、真实核验时间、币种、计费明细、关联方案）→ 校验结果关联方案与目标一致（不一致按 400 `INVALID_INPUT` 整批拒绝）→ 复用 2-7 的 `ReferenceQuoteRegistrationService` 统一登记（校验、去重，到期时间按 2-9 的平台有效期从核验时间一次算定）→ 成功后保存采集记录。报价与采集记录在同一事务内提交。
- **采集记录**：V13 建立 `collection_run` 表（编号、第三方平台、记录时间、状态、原因、算力租赁方案，沿用词汇表命名）。成功记录 `status = SUCCESS`、`reason` 留空、指向本次登记报价所属的方案；经记录的方案编号可回查参考报价及其来源链接（`reference_quote.source_url`）。`offer_id` 允许为空，为 2-12 的平台级采集失败记录预留。原样重复登记按规格第 3 节返回已有报价，但每次真实发生的采集各写一条记录，记录时间取采集发生时刻。
- **接通 2-2 的查询**：`CollectionRunQueryService` 从空页占位改为真实读取 `collection_run`，`GET /api/v1/admin/collection-runs` 保留管理员门禁（401 `AUTH_REQUIRED` / 403 `FORBIDDEN` 先于查询）、平台名称精确筛选（未知平台返回空页而非错误）与分页约定（页码从 1 起、默认 20 条、上限 100 条、越界 `INVALID_INPUT`）；按记录时间倒序、同时间按编号倒序返回。
- **边界**：采集登记失败（来源不合规、报价不成立、核验时间冲突）沿 2-7 的错误码抛出，不写报价、不留成功记录；采集失败的落库处理留给 2-12。

实现提交：`90e5626`。

### 验收口径

本票以本地测试替身走通采集接口、报价入库与成功记录入库，并用真实管理员 HTTP 请求核对结果；抽象接口的验收不替代 ADR 0025 要求的真实平台联调验收（至少一家平台支持自动采集）。

## TDD 证据

测试类 `QuoteCollectionTest`（`src/test/java/com/computenexus/offers/QuoteCollectionTest.java`），本地测试替身 `StubCollector` 实现 `ThirdPlatformCollector`，身份来自 foundation/06 真实种子与真实登录：

1. **红灯一（编译）**：先写 5 个用例与 2-2 访问测试的清理调整后运行定向测试，编译失败——`QuoteCollectionService`、`ThirdPlatformCollector`、`QuoteCollectionResult`、`QuoteCollectionTarget`、`QuoteCollectionOutcome` 等符号缺失。
2. **红灯二（行为）**：补 V13 迁移、领域/仓储与 `collect` 骨架后，5 个用例 3 失败 2 错误：主场景与有效期用例遇骨架 `UnsupportedOperationException`，列表用例断言真实行但查询仍返回空页，两个拒绝用例因骨架未校验而不抛 `BizException`。期间修正测试自身一处错误（核对 2-9 接口误用 POST，改为 PUT）。
3. **绿灯**：实现 `QuoteCollectionService` 与 `CollectionRunQueryService` 真实读取后，定向测试 14 项通过（QuoteCollectionTest 5 + AdminCollectionRunAccessTest 9）。用例覆盖：
   - 成功采集经真实管理员 HTTP 核对：`GET /admin/collection-runs` 返回本次成功记录（平台名、记录时间、`SUCCESS`、方案编号，无 `reason` 字段）；独立 SQL 回查报价行（来源、币种、计费明细、核验时间、默认 24 小时到期）与采集记录行一致；经记录的方案编号回查报价来源链接，与采集结果一致（可追溯）。
   - 采集登记沿用 2-9：平台有效期配置为 48 小时后，采集报价到期 = 核验时间 + 48 小时。
   - 列表真实读取：按记录时间倒序；平台筛选只返回该平台记录；分页（`page=2&pageSize=1` → 总页数 3）；未知平台名返回 200 空页。
   - 拒绝路径：方案不存在 `404 OFFER_NOT_FOUND`、结果缺来源 `422 INVALID_SOURCE`、缺核验时间 `422 INVALID_QUOTE`、结果关联方案与目标不一致 `400 INVALID_INPUT`，均不写报价、不留采集记录。
   - 既有 2-2 访问测试 9 项保持通过（门禁、分页校验、门禁先于查询等行为不变）。
4. **全量验证**：`mvn clean verify` 通过，Flyway 13 个迁移全部应用（now at version v13），200 项测试 0 失败、0 错误、0 跳过。
5. **code-review 双轴审查**：Standards 轴两条「硬违规」经核实为假阳性（票与 spec.md 属主仓未提交的共享文件，GLOSSARY 工作副本已含「采集记录」「自动采集」词条）；采纳两项修复——①采集结果关联方案与目标不一致的校验（补 `INVALID_INPUT` 用例），②仓储 `count`/`findPage` 条件构造统一。判断题未采纳并记录理由：测试删表清单跨类重复（各测试类自带清理是仓库既有模式）、防御性 `PLATFORM_NOT_FOUND`（07 票登记服务同款先例）、重复采集各写一条记录（采集记录按次回查为规格第 3 节口径）、`offer_id` 可空（为 2-12 预留，迁移注释已说明）。
6. **修复后复测**：全量 `mvn clean verify` 再次通过，200 项测试 0 失败、0 错误。
